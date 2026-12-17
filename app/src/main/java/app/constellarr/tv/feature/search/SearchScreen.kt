package app.constellarr.tv.feature.search

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.feature.explore.libraryShortcut
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.MoviesApi
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.SearchTitle
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.TvApi
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.TvCallout
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvMediaRail
import app.constellarr.tv.core.ui.TvPosterCard
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.tvDpadTextNavigation
import app.constellarr.tv.core.ui.TvSkeletonPosterRail
import app.constellarr.tv.core.ui.resolveArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val permissions = signedIn.user?.permissions.orEmpty()
    val canLibraryRead = Permissions.LIBRARY_READ in permissions
    val canDiscover = canLibraryRead ||
        Permissions.REQUESTS_WRITE in permissions ||
        Permissions.REQUESTS_READ in permissions

    var queryText by remember { mutableStateOf("") }
    var settledQuery by remember { mutableStateOf("") }
    var voiceNotice by remember { mutableStateOf<String?>(null) }

    var cachedMovies by remember(signedIn.connection) { mutableStateOf<List<Movie>>(emptyList()) }
    var cachedSeries by remember(signedIn.connection) { mutableStateOf<List<Series>>(emptyList()) }
    var libraryLoading by remember(signedIn.connection) { mutableStateOf(false) }
    var libraryError by remember(signedIn.connection) { mutableStateOf<String?>(null) }
    var libraryRefreshTick by remember { mutableIntStateOf(0) }

    var movieHits by remember { mutableStateOf<List<SearchTitle>>(emptyList()) }
    var tvHits by remember { mutableStateOf<List<SearchTitle>>(emptyList()) }
    var discoveryLoading by remember { mutableStateOf(false) }
    var discoveryError by remember { mutableStateOf<String?>(null) }
    var discoveryNotSetUp by remember { mutableStateOf<String?>(null) }
    var discoveryRetryTick by remember { mutableIntStateOf(0) }

    var openingImdbId by remember { mutableStateOf<String?>(null) }
    var resolveError by remember { mutableStateOf<String?>(null) }

    val voiceIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Search movies and TV")
        }
    }
    val voiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
            if (!spoken.isNullOrEmpty()) {
                voiceNotice = null
                queryText = spoken
                settledQuery = spoken
            }
        }
    }

    // Load and cache library movies + TV once for instant in-library filtering.
    LaunchedEffect(signedIn.connection, canLibraryRead, libraryRefreshTick) {
        if (!canLibraryRead) {
            cachedMovies = emptyList()
            cachedSeries = emptyList()
            libraryError = null
            libraryLoading = false
            return@LaunchedEffect
        }
        libraryLoading = cachedMovies.isEmpty() && cachedSeries.isEmpty()
        try {
            val (movies, series) = coroutineScope {
                val moviesDeferred = async { MoviesApi.listMovies(signedIn.api) }
                val seriesDeferred = async { TvApi.listSeries(signedIn.api) }
                moviesDeferred.await() to seriesDeferred.await()
            }
            cachedMovies = movies
            cachedSeries = series
            libraryError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            libraryError = e.message?.takeIf { it.isNotBlank() } ?: "Could not load your library."
        } finally {
            libraryLoading = false
        }
    }

    LaunchedEffect(signedIn.connection, sessionManager, canLibraryRead) {
        if (!canLibraryRead) return@LaunchedEffect
        sessionManager.events.collect { event ->
            val refresh = event is ServerEvent.Resync ||
                (event is ServerEvent.TopicChanged && (event.topic == "movies" || event.topic == "tv"))
            if (refresh) {
                libraryRefreshTick++
            }
        }
    }

    LaunchedEffect(queryText) {
        val trimmed = queryText.trim()
        if (trimmed.isEmpty()) {
            settledQuery = ""
            return@LaunchedEffect
        }
        delay(400L)
        settledQuery = trimmed
    }

    LaunchedEffect(signedIn.connection, settledQuery, canDiscover, discoveryRetryTick) {
        resolveError = null
        if (!canDiscover || settledQuery.isBlank()) {
            movieHits = emptyList()
            tvHits = emptyList()
            discoveryLoading = false
            discoveryError = null
            discoveryNotSetUp = null
            return@LaunchedEffect
        }
        discoveryLoading = true
        discoveryError = null
        discoveryNotSetUp = null
        try {
            val (movies, tv) = coroutineScope {
                val moviesDeferred = async { DiscoveryApi.searchTitles(signedIn.api, "movie", settledQuery) }
                val tvDeferred = async { DiscoveryApi.searchTitles(signedIn.api, "tv", settledQuery) }
                moviesDeferred.await() to tvDeferred.await()
            }
            movieHits = movies
            tvHits = tv
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            movieHits = emptyList()
            tvHits = emptyList()
            if (e.status == 503) {
                discoveryNotSetUp = e.message.ifBlank { "Discovery search is not set up on this server yet." }
            } else {
                discoveryError = e.message.ifBlank { "Search failed." }
            }
        } catch (e: Throwable) {
            movieHits = emptyList()
            tvHits = emptyList()
            discoveryError = e.message?.takeIf { it.isNotBlank() } ?: "Search failed."
        } finally {
            discoveryLoading = false
        }
    }

    val activeQuery = queryText.trim()
    val libraryHits = remember(cachedMovies, cachedSeries, activeQuery, canLibraryRead) {
        if (!canLibraryRead || activeQuery.isEmpty()) {
            emptyList()
        } else {
            rankLibrarySearch(cachedMovies, cachedSeries, activeQuery)
        }
    }

    fun openSearchHit(mediaType: String, hit: SearchTitle) {
        if (openingImdbId != null || hit.imdbId.isBlank()) return
        openingImdbId = hit.imdbId
        resolveError = null
        scope.launch {
            try {
                val view = DiscoveryApi.getTitleByImdb(signedIn.api, mediaType, hit.imdbId)
                val libraryId = view.card.libraryShortcut(signedIn)
                if (libraryId != null) {
                    if (mediaType == "movie") onOpenMovie(libraryId) else onOpenSeries(libraryId)
                } else {
                    val targetTmdbId = view.tmdbId.takeIf { it > 0 } ?: view.card.tmdbId
                    onOpenExploreTitle(mediaType, targetTmdbId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                resolveError = e.message?.takeIf { it.isNotBlank() } ?: "Could not open ${hit.title}."
            } finally {
                openingImdbId = null
            }
        }
    }

    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background),
        contentPadding = PaddingValues(vertical = ConstellarrSpace.OverscanVertical),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xl),
    ) {
        item(key = "search-header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                Text(
                    text = "Search",
                    style = ConstellarrType.PageTitle,
                )

                val focusManager = LocalFocusManager.current
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                ) {
                    OutlinedTextField(
                        value = queryText,
                        onValueChange = {
                            voiceNotice = null
                            queryText = it
                        },
                        modifier = Modifier
                            .weight(1f)
                            .tvDpadTextNavigation(focusManager),
                        singleLine = true,
                        textStyle = ConstellarrType.Body.copy(color = ConstellarrColors.Foreground),
                        placeholder = {
                            Text(
                                text = "Search movies, TV series, or year",
                                style = ConstellarrType.Body.copy(color = ConstellarrColors.FaintForeground),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = ConstellarrColors.MutedForeground,
                            )
                        },
                        trailingIcon = if (openingImdbId != null) {
                            {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = ConstellarrColors.Signal,
                                )
                            }
                        } else {
                            null
                        },
                        shape = RoundedCornerShape(ConstellarrRadius.Md),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = ConstellarrColors.Card,
                            unfocusedContainerColor = ConstellarrColors.Card,
                            focusedBorderColor = ConstellarrColors.Foreground,
                            unfocusedBorderColor = ConstellarrColors.Border,
                            cursorColor = ConstellarrColors.Foreground,
                            focusedTextColor = ConstellarrColors.Foreground,
                            unfocusedTextColor = ConstellarrColors.Foreground,
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                settledQuery = queryText.trim()
                            },
                        ),
                    )

                    if (queryText.isNotEmpty()) {
                        TvSecondaryButton(
                            label = "Clear",
                            icon = Icons.Rounded.Clear,
                            onClick = {
                                queryText = ""
                                settledQuery = ""
                                resolveError = null
                            },
                        )
                    }

                    TvSecondaryButton(
                        label = "Voice",
                        icon = Icons.Rounded.Mic,
                        onClick = {
                            val canRecognize = voiceIntent.resolveActivity(context.packageManager) != null
                            if (!canRecognize) {
                                voiceNotice = "Voice search is not available on this device."
                            } else {
                                voiceNotice = null
                                runCatching { voiceLauncher.launch(voiceIntent) }.onFailure {
                                    voiceNotice = "Voice search could not start on this device."
                                }
                            }
                        },
                    )
                }

                voiceNotice?.let { notice ->
                    TvCallout(
                        title = notice,
                        tone = StatusTone.Neutral,
                    )
                }

                resolveError?.let { error ->
                    TvErrorState(
                        title = "Could not open title",
                        message = error,
                    )
                }
            }
        }

        if (!canLibraryRead && !canDiscover) {
            item(key = "search-forbidden") {
                TvEmptyState(
                    title = "Search is not available for this account",
                    message = "Your account needs library or request access to search titles.",
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        } else if (activeQuery.isEmpty()) {
            item(key = "search-idle") {
                TvEmptyState(
                    title = "Find movies and TV series",
                    message = "Type a title or release year above, or press Voice to search your library and TMDB.",
                    modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                )
            }
        } else {
            if (canLibraryRead && libraryError != null && libraryHits.isEmpty()) {
                item(key = "library-error") {
                    TvErrorState(
                        title = "Could not search your library",
                        message = libraryError!!,
                        onRetry = { libraryRefreshTick++ },
                        modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    )
                }
            }

            if (libraryHits.isNotEmpty()) {
                item(key = "rail-library") {
                    TvMediaRail(title = "In Your Library") {
                        items(
                            items = libraryHits,
                            key = { "${it.kind}-${it.id}" },
                        ) { hit ->
                            val subtitle = listOfNotNull(
                                hit.year.takeIf { it > 0 }?.toString(),
                                if (hit.kind == MediaKind.Movie) "Movie" else "Series",
                            ).joinToString(" · ")
                            TvPosterCard(
                                title = hit.title,
                                subtitle = subtitle,
                                artwork = resolveArtwork(serverUrl, token, hit.poster, 320),
                                kind = hit.kind,
                                inLibrary = true,
                                rating = hit.rating,
                                progress = hit.progress,
                                onClick = {
                                    if (hit.kind == MediaKind.Movie) onOpenMovie(hit.id) else onOpenSeries(hit.id)
                                },
                            )
                        }
                    }
                }
            }

            val waitingForDebounce = activeQuery != settledQuery
            if (canDiscover && (discoveryLoading || waitingForDebounce)) {
                item(key = "discovery-loading") {
                    TvSkeletonPosterRail()
                }
            } else if (canDiscover && discoveryNotSetUp != null) {
                item(key = "discovery-not-setup") {
                    TvCallout(
                        title = "Discovery search is not set up yet",
                        message = discoveryNotSetUp,
                        tone = StatusTone.Neutral,
                        modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    )
                }
            } else if (canDiscover && discoveryError != null) {
                item(key = "discovery-error") {
                    TvErrorState(
                        title = "Could not search new titles",
                        message = discoveryError!!,
                        onRetry = { discoveryRetryTick++ },
                        modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                    )
                }
            } else {
                if (movieHits.isNotEmpty()) {
                    item(key = "rail-movies") {
                        TvMediaRail(title = "Movies to Add / Request") {
                            items(
                                items = movieHits,
                                key = { "movie-${it.imdbId}-${it.title}" },
                            ) { hit ->
                                val subtitle = listOfNotNull(
                                    hit.year.takeIf { it > 0 }?.toString(),
                                    if (openingImdbId == hit.imdbId) "Opening…" else "Movie",
                                ).joinToString(" · ")
                                TvPosterCard(
                                    title = hit.title,
                                    subtitle = subtitle,
                                    artwork = resolveArtwork(serverUrl, token, hit.poster, 320),
                                    kind = MediaKind.Movie,
                                    rating = hit.rating,
                                    onClick = { openSearchHit("movie", hit) },
                                )
                            }
                        }
                    }
                }

                if (tvHits.isNotEmpty()) {
                    item(key = "rail-tv") {
                        TvMediaRail(title = "TV Series to Add / Request") {
                            items(
                                items = tvHits,
                                key = { "tv-${it.imdbId}-${it.title}" },
                            ) { hit ->
                                val subtitle = listOfNotNull(
                                    hit.year.takeIf { it > 0 }?.toString(),
                                    hit.totalSeasons?.takeIf { it > 0 }?.let { "$it seasons" },
                                    if (openingImdbId == hit.imdbId) "Opening…" else null,
                                ).joinToString(" · ").ifEmpty { "Series" }
                                TvPosterCard(
                                    title = hit.title,
                                    subtitle = subtitle,
                                    artwork = resolveArtwork(serverUrl, token, hit.poster, 320),
                                    kind = MediaKind.Tv,
                                    rating = hit.rating,
                                    onClick = { openSearchHit("tv", hit) },
                                )
                            }
                        }
                    }
                }

                val isEmpty = !libraryLoading &&
                    libraryHits.isEmpty() &&
                    movieHits.isEmpty() &&
                    tvHits.isEmpty() &&
                    libraryError == null &&
                    discoveryError == null
                if (isEmpty) {
                    item(key = "search-empty") {
                        TvEmptyState(
                            title = "No matches for \"$settledQuery\"",
                            message = "Try a different title, spelling, or release year.",
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        )
                    }
                }
            }
        }
    }
}
