package app.constellarr.tv.feature.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import app.constellarr.tv.core.ui.TrailerButton
import app.constellarr.tv.core.api.DiscoveryApi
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

private enum class TitlePendingConfirm { Manual, Request }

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
    var seasons by remember(normalizedType, tmdbId) { mutableStateOf(emptyList<Int>()) }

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
    val canWriteLibrary = signedIn.hasPermission(Permissions.LIBRARY_WRITE) && signedIn.hasPermission(Permissions.LIBRARY_READ)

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
            val canRequest = card.canRequest(signedIn)
            val scopeLabel = if (card.mediaType != "tv") card.title else
                if (seasons.isEmpty()) "${card.title} (all seasons, including future seasons)"
                else "${card.title} (seasons ${seasons.sorted().joinToString()})"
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
                            val id = card.libraryId
                            when {
                                !id.isNullOrBlank() && card.mediaType == "movie" && card.libraryStatus == "available" ->
                                    TvPrimaryButton("Play", { onPlay(PlaybackTarget.Movie(id)) })
                                !id.isNullOrBlank() -> TvPrimaryButton("Open in library", {
                                    if (card.mediaType == "movie") onOpenMovie(id) else onOpenSeries(id)
                                })
                                canRequest -> TvPrimaryButton("Request title", { pendingConfirm = TitlePendingConfirm.Request })
                                canWriteLibrary -> TvPrimaryButton("Choose release", { pendingConfirm = TitlePendingConfirm.Manual })
                                else -> TvSecondaryButton("Back", onBack)
                            }
                        },
                        secondaryAction = {
                            TrailerButton(view.trailers.firstOrNull()?.key)
                        },
                    )
                }
                if (canRequest && card.mediaType == "tv" && view.seasons.any { it.number > 0 }) {
                    item {
                        Column(Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal)) {
                            Text("Request seasons", style = ConstellarrType.Heading)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                TvFilterChip("All seasons", seasons.isEmpty(), onClick = { seasons = emptyList() })
                                view.seasons.filter { it.number > 0 }.forEach { season ->
                                    val n = season.number
                                    TvFilterChip("S$n", n in seasons, onClick = {
                                        seasons = if (n in seasons) seasons - n else seasons + n
                                    })
                                }
                            }
                            TvSecondaryButton("Request selection", { pendingConfirm = TitlePendingConfirm.Request })
                        }
                    }
                } else if (canRequest && !card.libraryId.isNullOrBlank()) {
                    item {
                        TvSecondaryButton("Request title", { pendingConfirm = TitlePendingConfirm.Request },
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal))
                    }
                }
                if (canRequest && canWriteLibrary && card.libraryId.isNullOrBlank()) {
                    item {
                        TvSecondaryButton("Choose release", { pendingConfirm = TitlePendingConfirm.Manual },
                            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal))
                    }
                }

                userRequest?.let { req ->
                    item(key = "title-user-request") {
                        val state = resolveRequestState(req, canApprove = false)
                        val note = state.detail ?: "Requested ${formatRelativeOrDate(req.createdAt)}"
                        TvCallout(
                            title = "Your request · ${state.status.label}",
                            message = note + req.seasonSuffix(),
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
                                                signedIn = signedIn,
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

            pendingConfirm?.let { choice ->
                val manual = choice == TitlePendingConfirm.Manual
                TvConfirmDialog(
                    title = if (manual) "Choose a release for ${card.title}?" else "Request $scopeLabel?",
                    message = if (manual) "Constellarr will add this title for manual selection. No download starts until you confirm a release."
                        else "Send this request for approval. Existing requests will include any additional seasons.",
                    confirmLabel = if (manual) "Continue" else "Request",
                    busy = actionBusy, error = confirmError,
                    onDismiss = { confirmError = null; pendingConfirm = null },
                    onConfirm = {
                        if (!actionBusy) {
                            actionBusy = true
                            confirmError = null
                            scope.launch {
                                try {
                                    val updated = DiscoveryApi.acquire(signedIn.api, card, manual, seasons)
                                    titleView = view.copy(card = updated)
                                    pendingConfirm = null
                                    reloadTick++
                                    val id = updated.libraryId
                                    if (manual && !id.isNullOrBlank()) {
                                        if (card.mediaType == "movie") onOpenMovie(id) else onOpenSeries(id)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    confirmError = describeApiError(e)
                                } finally {
                                    actionBusy = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }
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
