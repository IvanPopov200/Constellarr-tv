package app.constellarr.tv.feature.explore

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.AddChoice
import app.constellarr.tv.core.api.AddOptions
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.MediaRequest
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.RequestFilter
import app.constellarr.tv.core.api.RequestsApi
import app.constellarr.tv.core.api.TitlePerson
import app.constellarr.tv.core.api.TitleView
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.ArtworkRequest
import app.constellarr.tv.core.ui.ConstellarrImage
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.TvCallout
import app.constellarr.tv.core.ui.TvConfirmDialog
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvFilterChip
import app.constellarr.tv.core.ui.TvGlassPill
import app.constellarr.tv.core.ui.TvHeroBanner
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvMediaRail
import app.constellarr.tv.core.ui.TvPosterCard
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.TvSectionHeader
import app.constellarr.tv.core.ui.TvSkeletonPosterRail
import app.constellarr.tv.core.ui.formatRelativeOrDate
import app.constellarr.tv.core.ui.resolveArtwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface TitlePendingConfirm {
    data class Add(val choice: AddChoice, val confirmLabel: String) : TitlePendingConfirm
    data object Request : TitlePendingConfirm
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExploreTitleScreen(
    mediaType: String,
    tmdbId: Int,
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    onPlay: (PlaybackTarget) -> Unit,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
    onBack: () -> Unit,
) {
    val normalizedType = if (mediaType == "tv") "tv" else "movie"
    val allowed = canAccessExplore(signedIn)

    if (!allowed) {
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
            TvSecondaryButton(
                label = "Back",
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack,
            )
            TvEmptyState(
                title = "Explore is not available for this account",
                message = "Your account needs library or request permissions to view title details.",
            )
        }
        return
    }

    val scope = rememberCoroutineScope()
    var titleView by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<TitleView?>(null) }
    var loading by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf(true) }
    var error by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<Throwable?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }

    var relatedRows by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<List<ExploreRow>?>(null) }
    var relatedLoading by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf(true) }
    var relatedError by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<String?>(null) }
    var relatedTick by remember { mutableIntStateOf(0) }

    var userRequest by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<MediaRequest?>(null) }
    var addOptions by remember(signedIn.connection, normalizedType) { mutableStateOf<AddOptions?>(null) }
    var addChoice by remember(normalizedType, tmdbId) { mutableStateOf(defaultAddChoice(normalizedType)) }
    var showAddOptions by remember(normalizedType, tmdbId) { mutableStateOf(false) }

    var pendingConfirm by remember { mutableStateOf<TitlePendingConfirm?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var confirmError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(signedIn.connection, normalizedType, tmdbId, reloadTick) {
        if (titleView == null) loading = true
        try {
            titleView = DiscoveryApi.getTitleByTmdb(signedIn.api, normalizedType, tmdbId)
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (titleView == null) error = e
        } finally {
            loading = false
        }
    }

    LaunchedEffect(signedIn.connection, normalizedType, tmdbId, relatedTick) {
        if (relatedRows == null) relatedLoading = true
        relatedError = null
        try {
            relatedRows = DiscoveryApi.getTitleRows(signedIn.api, normalizedType, tmdbId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            relatedError = describeApiError(e)
        } finally {
            relatedLoading = false
        }
    }

    val loadedCard = titleView?.card
    val canReadRequests = signedIn.hasPermission(Permissions.REQUESTS_READ)
    val canWriteLibrary = signedIn.hasPermission(Permissions.LIBRARY_WRITE)

    LaunchedEffect(signedIn.connection, loadedCard?.imdbId, loadedCard?.mediaType, canReadRequests, reloadTick) {
        val imdbId = loadedCard?.imdbId?.takeIf { it.isNotBlank() }
        val userId = signedIn.user?.id
        if (!canReadRequests || imdbId == null || userId.isNullOrBlank()) {
            userRequest = null
            return@LaunchedEffect
        }
        try {
            val response = RequestsApi.listRequests(
                client = signedIn.api,
                filter = RequestFilter(type = loadedCard.mediaType, q = imdbId),
            )
            userRequest = RequestsApi.latestRequestFor(
                requests = response.requests,
                userId = userId,
                mediaType = loadedCard.mediaType,
                imdbId = imdbId,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Non-blocking secondary info; ignore transient failures.
        }
    }

    LaunchedEffect(signedIn.connection, normalizedType, canWriteLibrary) {
        if (!canWriteLibrary) {
            addOptions = null
            return@LaunchedEffect
        }
        try {
            addOptions = DiscoveryApi.getAddOptions(signedIn.api, normalizedType)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            addOptions = AddOptions(emptyList(), emptyList())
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

    val notSetUp = if (titleView == null) notSetUpReason(error) else null
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    when {
        loading && titleView == null -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ConstellarrColors.Background),
            ) {
                TvLoadingSkeleton(showHero = true, railCount = 2)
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
                TvSecondaryButton(
                    label = "Back",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack,
                )
                TvEmptyState(
                    title = "Explore is not set up yet",
                    message = notSetUp,
                )
            }
        }

        error != null && titleView == null -> {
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
                TvSecondaryButton(
                    label = "Back",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack,
                )
                TvErrorState(
                    title = "Could not load title",
                    message = describeApiError(error!!),
                    onRetry = {
                        error = null
                        reloadTick++
                    },
                )
            }
        }

        else -> {
            val view = titleView ?: return
            val card = view.card
            val action = resolveTitleAction(card) { signedIn.hasPermission(it) }
            val status = exploreCardStatus(card)
            val meta = listOfNotNull(
                card.year?.takeIf { it > 0 }?.toString(),
                if (card.mediaType == "movie") "Movie" else "Series",
                view.studio.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            val logoRequest = resolveArtwork(serverUrl, token, view.logo, 480)
            val backdropRequest = resolveArtwork(serverUrl, token, view.backdrop.ifBlank { card.backdrop }, 1280)
            val posterRequest = resolveArtwork(serverUrl, token, card.poster, 480)

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ConstellarrColors.Background),
                contentPadding = PaddingValues(bottom = ConstellarrSpace.OverscanVertical),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xl),
            ) {
                item(key = "title-hero") {
                    TvHeroBanner(
                        eyebrow = if (card.mediaType == "movie") "Movie" else "TV Series",
                        title = card.title,
                        meta = meta,
                        summary = view.tagline.takeIf { it.isNotBlank() },
                        backdrop = backdropRequest,
                        poster = posterRequest,
                        logo = logoRequest,
                        kind = cardMediaKind(card.mediaType),
                        rating = card.rating.takeIf { it > 0.0 },
                        status = status,
                        primaryAction = {
                            HeroPrimaryCta(
                                card = card,
                                action = action,
                                choice = addChoice,
                                busy = actionBusy,
                                onPlay = onPlay,
                                onOpenMovie = onOpenMovie,
                                onOpenSeries = onOpenSeries,
                                onPromptAdd = { chosen, label ->
                                    confirmError = null
                                    pendingConfirm = TitlePendingConfirm.Add(chosen, label)
                                },
                                onPromptRequest = {
                                    confirmError = null
                                    pendingConfirm = TitlePendingConfirm.Request
                                },
                                onBack = onBack,
                            )
                        },
                        secondaryAction = {
                            HeroSecondaryCta(
                                card = card,
                                action = action,
                                showAddOptions = showAddOptions,
                                busy = actionBusy,
                                onOpenMovie = onOpenMovie,
                                onToggleAddOptions = { showAddOptions = !showAddOptions },
                                onBack = onBack,
                            )
                        },
                    )
                }

                if (action == TitleAction.Add && card.imdbId.isNullOrBlank()) {
                    item(key = "title-no-imdb") {
                        TvCallout(
                            title = "No IMDb match",
                            message = "TMDB has no IMDb ID for this title yet, so the library cannot add it.",
                            tone = StatusTone.Signal,
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        )
                    }
                }

                if (action == TitleAction.Add && showAddOptions && !card.imdbId.isNullOrBlank()) {
                    item(key = "title-add-options") {
                        AddOptionsPanel(
                            choice = addChoice,
                            options = addOptions,
                            busy = actionBusy,
                            onChoiceChange = { addChoice = it },
                            onAddWithoutSearch = {
                                val movieChoice = addChoice as? AddChoice.Movie ?: return@AddOptionsPanel
                                confirmError = null
                                pendingConfirm = TitlePendingConfirm.Add(
                                    choice = movieChoice.copy(search = false),
                                    confirmLabel = "Add",
                                )
                            },
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        )
                    }
                }

                userRequest?.let { req ->
                    item(key = "title-user-request") {
                        val state = resolveRequestState(req, canApprove = false)
                        val note = state.detail ?: "Requested ${formatRelativeOrDate(req.createdAt)}"
                        TvCallout(
                            title = "Your request · ${state.status.label}",
                            message = note,
                            tone = state.status.tone,
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                        )
                    }
                }

                if (card.overview.isNotBlank() || view.keywords.isNotEmpty()) {
                    item(key = "title-overview") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                        ) {
                            if (card.overview.isNotBlank()) {
                                Text(
                                    text = card.overview,
                                    style = ConstellarrType.Body.copy(
                                        color = ConstellarrColors.Foreground.copy(alpha = 0.88f),
                                    ),
                                    modifier = Modifier.widthIn(max = 780.dp),
                                )
                            }
                            if (view.keywords.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                                ) {
                                    view.keywords.take(10).forEach { keyword ->
                                        TvGlassPill {
                                            Text(
                                                text = keyword,
                                                style = ConstellarrType.Caption.copy(
                                                    color = ConstellarrColors.MutedForeground,
                                                ),
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (view.people.isNotEmpty()) {
                    item(key = "title-cast") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                        ) {
                            TvSectionHeader(
                                title = "Cast & crew",
                                modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = ConstellarrSpace.OverscanHorizontal),
                                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
                            ) {
                                items(
                                    items = view.people,
                                    key = { "${it.id}-${it.role}-${it.name}" },
                                ) { person ->
                                    PersonCard(
                                        person = person,
                                        photo = resolveArtwork(serverUrl, token, person.photo, 180),
                                    )
                                }
                            }
                        }
                    }
                }

                when {
                    relatedLoading && relatedRows == null -> {
                        item(key = "related-loading") {
                            TvSkeletonPosterRail()
                        }
                    }

                    relatedError != null && relatedRows == null -> {
                        item(key = "related-error") {
                            TvCallout(
                                title = "Related titles did not load",
                                message = relatedError,
                                tone = StatusTone.Signal,
                                actionLabel = "Try again",
                                onAction = { relatedTick++ },
                                modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                            )
                        }
                    }

                    else -> {
                        val nonEmptyRelated = relatedRows.orEmpty().filter { it.cards.isNotEmpty() }
                        items(
                            items = nonEmptyRelated,
                            key = { "related-${it.id}" },
                        ) { row ->
                            TvMediaRail(title = row.title) {
                                items(
                                    items = row.cards,
                                    key = { "${row.id}-${it.mediaType}-${it.tmdbId}" },
                                ) { relCard ->
                                    val subtitle = relCard.year?.takeIf { it > 0 }?.toString()
                                        ?: if (relCard.mediaType == "movie") "Movie" else "Series"
                                    TvPosterCard(
                                        title = relCard.title,
                                        subtitle = subtitle,
                                        artwork = resolveArtwork(serverUrl, token, relCard.poster, 320),
                                        kind = cardMediaKind(relCard.mediaType),
                                        status = exploreCardStatus(relCard),
                                        inLibrary = relCard.libraryStatus == "available",
                                        rating = relCard.rating.takeIf { it > 0.0 },
                                        progress = if (relCard.libraryStatus == "downloading") relCard.progress?.toFloat() else null,
                                        onClick = {
                                            openExploreCard(
                                                card = relCard,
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

            when (val confirm = pendingConfirm) {
                is TitlePendingConfirm.Add -> {
                    val imdbId = card.imdbId.orEmpty()
                    TvConfirmDialog(
                        title = "Add ${card.title}?",
                        message = describeAdd(card.title, confirm.choice, addOptions),
                        confirmLabel = confirm.confirmLabel,
                        busy = actionBusy,
                        error = confirmError,
                        onDismiss = {
                            confirmError = null
                            pendingConfirm = null
                        },
                        onConfirm = {
                            if (actionBusy || imdbId.isBlank()) return@TvConfirmDialog
                            actionBusy = true
                            confirmError = null
                            scope.launch {
                                try {
                                    val id = DiscoveryApi.addTitle(signedIn.api, card, imdbId, confirm.choice)
                                    pendingConfirm = null
                                    if (card.mediaType == "movie") onOpenMovie(id) else onOpenSeries(id)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    confirmError = describeApiError(e)
                                } finally {
                                    actionBusy = false
                                }
                            }
                        },
                    )
                }

                TitlePendingConfirm.Request -> {
                    val scopePhrase = if (card.mediaType == "tv") "${card.title}, every season," else card.title
                    TvConfirmDialog(
                        title = "Request ${card.title}?",
                        message = "An administrator will be asked to add $scopePhrase to the library. You can follow its progress here.",
                        confirmLabel = "Request",
                        busy = actionBusy,
                        error = confirmError,
                        onDismiss = {
                            confirmError = null
                            pendingConfirm = null
                        },
                        onConfirm = {
                            if (actionBusy) return@TvConfirmDialog
                            actionBusy = true
                            confirmError = null
                            scope.launch {
                                try {
                                    DiscoveryApi.requestTitle(signedIn.api, card.mediaType, card.tmdbId)
                                    pendingConfirm = null
                                    reloadTick++
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    confirmError = describeApiError(e)
                                } finally {
                                    actionBusy = false
                                }
                            }
                        },
                    )
                }

                null -> Unit
            }
        }
    }
}

@Composable
private fun HeroPrimaryCta(
    card: ExploreCard,
    action: TitleAction,
    choice: AddChoice,
    busy: Boolean,
    onPlay: (PlaybackTarget) -> Unit,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onPromptAdd: (AddChoice, String) -> Unit,
    onPromptRequest: () -> Unit,
    onBack: () -> Unit,
) {
    when (action) {
        TitleAction.Library -> {
            val libraryId = card.libraryId ?: return
            if (card.mediaType == "movie" && card.libraryStatus == "available") {
                TvPrimaryButton(
                    label = "Play",
                    icon = Icons.Rounded.PlayArrow,
                    onClick = { onPlay(PlaybackTarget.Movie(libraryId)) },
                )
            } else {
                TvPrimaryButton(
                    label = "Open in library",
                    icon = Icons.Rounded.PlayArrow,
                    onClick = {
                        if (card.mediaType == "movie") onOpenMovie(libraryId) else onOpenSeries(libraryId)
                    },
                )
            }
        }

        TitleAction.Add -> {
            if (card.imdbId.isNullOrBlank()) {
                TvSecondaryButton(
                    label = "Back",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack,
                )
            } else {
                val searches = choice is AddChoice.Movie || (choice is AddChoice.Tv && choice.monitor != "none")
                val label = if (searches) "Add and search" else "Add"
                val submitted = when (choice) {
                    is AddChoice.Movie -> choice.copy(search = true)
                    is AddChoice.Tv -> choice.copy(search = choice.monitor != "none")
                }
                TvPrimaryButton(
                    label = label,
                    icon = Icons.Rounded.Add,
                    busy = busy,
                    onClick = { onPromptAdd(submitted, label) },
                )
            }
        }

        TitleAction.Request -> {
            TvPrimaryButton(
                label = "Request title",
                icon = Icons.Rounded.Add,
                busy = busy,
                onClick = onPromptRequest,
            )
        }

        TitleAction.Requested, TitleAction.None -> {
            TvSecondaryButton(
                label = "Back",
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack,
            )
        }
    }
}

@Composable
private fun HeroSecondaryCta(
    card: ExploreCard,
    action: TitleAction,
    showAddOptions: Boolean,
    busy: Boolean,
    onOpenMovie: (String) -> Unit,
    onToggleAddOptions: () -> Unit,
    onBack: () -> Unit,
) {
    when (action) {
        TitleAction.Library -> {
            val libraryId = card.libraryId
            if (libraryId != null && card.mediaType == "movie" && card.libraryStatus == "available") {
                TvSecondaryButton(
                    label = "Open in library",
                    onClick = { onOpenMovie(libraryId) },
                )
            } else {
                TvSecondaryButton(
                    label = "Back",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack,
                )
            }
        }

        TitleAction.Add -> {
            if (!card.imdbId.isNullOrBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm)) {
                    TvSecondaryButton(
                        label = if (showAddOptions) "Hide add options" else "Add options",
                        icon = Icons.Rounded.Tune,
                        enabled = !busy,
                        onClick = onToggleAddOptions,
                    )
                    TvSecondaryButton(
                        label = "Back",
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        enabled = !busy,
                        onClick = onBack,
                    )
                }
            }
        }

        TitleAction.Request -> {
            TvSecondaryButton(
                label = "Back",
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                enabled = !busy,
                onClick = onBack,
            )
        }

        TitleAction.Requested, TitleAction.None -> Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddOptionsPanel(
    choice: AddChoice,
    options: AddOptions?,
    busy: Boolean,
    onChoiceChange: (AddChoice) -> Unit,
    onAddWithoutSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(ConstellarrRadius.Xl)
    val profiles = options?.profiles.orEmpty()
    val roots = options?.roots.orEmpty()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ConstellarrColors.Card)
            .border(1.dp, ConstellarrColors.Border, shape)
            .padding(ConstellarrSpace.Xl),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
    ) {
        Text(text = "Add options", style = ConstellarrType.Heading)

        if (profiles.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm)) {
                Text(text = "Quality profile", style = ConstellarrType.Label.copy(color = ConstellarrColors.MutedForeground))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                ) {
                    TvFilterChip(
                        label = "Server default",
                        selected = choice.profileId.isEmpty(),
                        onClick = { onChoiceChange(choice.withProfile("")) },
                    )
                    profiles.forEach { profile ->
                        TvFilterChip(
                            label = profile.name,
                            selected = choice.profileId == profile.id,
                            onClick = { onChoiceChange(choice.withProfile(profile.id)) },
                        )
                    }
                }
            }
        }

        if (roots.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm)) {
                Text(text = "Root folder", style = ConstellarrType.Label.copy(color = ConstellarrColors.MutedForeground))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                ) {
                    TvFilterChip(
                        label = "Server default",
                        selected = choice.rootId.isEmpty(),
                        onClick = { onChoiceChange(choice.withRoot("")) },
                    )
                    roots.forEach { root ->
                        TvFilterChip(
                            label = root.path,
                            selected = choice.rootId == root.id,
                            onClick = { onChoiceChange(choice.withRoot(root.id)) },
                        )
                    }
                }
            }
        }

        when (choice) {
            is AddChoice.Movie -> {
                Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm)) {
                    Text(text = "Monitoring", style = ConstellarrType.Label.copy(color = ConstellarrColors.MutedForeground))
                    Row(horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm)) {
                        TvFilterChip(
                            label = "Monitored",
                            selected = choice.monitored,
                            onClick = { onChoiceChange(choice.copy(monitored = true)) },
                        )
                        TvFilterChip(
                            label = "Not monitored",
                            selected = !choice.monitored,
                            onClick = { onChoiceChange(choice.copy(monitored = false)) },
                        )
                    }
                }
                TvSecondaryButton(
                    label = "Add without searching",
                    enabled = !busy,
                    onClick = onAddWithoutSearch,
                )
            }

            is AddChoice.Tv -> {
                Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm)) {
                    Text(text = "Monitor mode", style = ConstellarrType.Label.copy(color = ConstellarrColors.MutedForeground))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                    ) {
                        SERIES_MONITOR_OPTIONS.forEach { (value, label) ->
                            TvFilterChip(
                                label = label,
                                selected = choice.monitor == value,
                                onClick = {
                                    onChoiceChange(choice.copy(monitor = value, search = value != "none"))
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun AddChoice.withProfile(profileId: String): AddChoice = when (this) {
    is AddChoice.Movie -> copy(profileId = profileId)
    is AddChoice.Tv -> copy(profileId = profileId)
}

private fun AddChoice.withRoot(rootId: String): AddChoice = when (this) {
    is AddChoice.Movie -> copy(rootId = rootId)
    is AddChoice.Tv -> copy(rootId = rootId)
}

@Composable
private fun PersonCard(
    person: TitlePerson,
    photo: ArtworkRequest?,
) {
    val initials = remember(person.name) {
        person.name
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifEmpty { "?" }
    }

    Column(
        modifier = Modifier.width(104.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xs),
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .clip(CircleShape)
                .background(ConstellarrColors.Raised)
                .border(1.dp, ConstellarrColors.BorderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            ConstellarrImage(
                request = photo,
                contentDescription = person.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                placeholder = {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = initials,
                            style = ConstellarrType.Heading.copy(color = ConstellarrColors.MutedForeground),
                        )
                    }
                },
                error = {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = initials,
                            style = ConstellarrType.Heading.copy(color = ConstellarrColors.MutedForeground),
                        )
                    }
                },
            )
        }
        Text(
            text = person.name,
            style = ConstellarrType.Label.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (person.role.isNotBlank()) {
            Text(
                text = person.role,
                style = ConstellarrType.Caption.copy(color = ConstellarrColors.FaintForeground),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}
