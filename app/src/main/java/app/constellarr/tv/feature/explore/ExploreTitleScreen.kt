package app.constellarr.tv.feature.explore

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.MediaRequest
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.RequestFilter
import app.constellarr.tv.core.api.RequestsApi
import app.constellarr.tv.core.api.TitleView
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.ui.HeroArt
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueeActionSheet
import app.constellarr.tv.core.ui.MarqueeButton
import app.constellarr.tv.core.ui.MarqueeHeroInfo
import app.constellarr.tv.core.ui.MarqueeIconButton
import app.constellarr.tv.core.ui.MarqueePill
import app.constellarr.tv.core.ui.MarqueePosterCard
import app.constellarr.tv.core.ui.MarqueeRow
import app.constellarr.tv.core.ui.MarqueeToastHost
import app.constellarr.tv.core.ui.SheetAction
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvLoadingSkeleton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.color
import app.constellarr.tv.core.ui.formatRelativeOrDate
import app.constellarr.tv.core.ui.heroBackdropSrc
import app.constellarr.tv.core.ui.rememberMarqueeToast
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.feature.common.TitleButtonGap
import app.constellarr.tv.feature.common.TitlePageLayout
import app.constellarr.tv.feature.common.castShelf
import app.constellarr.tv.feature.common.factsShelf
import app.constellarr.tv.feature.common.rememberTrailerOpener
import app.constellarr.tv.feature.common.shelfBackground
import app.constellarr.tv.feature.common.trailerKey
import kotlinx.coroutines.CancellationException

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
    val stateModifier = Modifier
        .fillMaxSize()
        .background(ConstellarrColors.Background)
        .padding(horizontal = Marquee.Edge, vertical = ConstellarrSpace.OverscanVertical + 16.dp)

    if (!allowed) {
        Box(modifier = stateModifier) {
            TvEmptyState(
                title = "Discover is not available for this account",
                message = "Your account needs library or request permissions to view title details.",
                actionLabel = "Go back",
                onAction = onBack,
            )
        }
        return
    }

    var titleView by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<TitleView?>(null) }
    var loading by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf(true) }
    var error by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<Throwable?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var relatedRows by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<List<ExploreRow>?>(null) }
    var userRequest by remember(signedIn.connection, normalizedType, tmdbId) { mutableStateOf<MediaRequest?>(null) }
    var seasons by remember(normalizedType, tmdbId) { mutableStateOf(emptyList<Int>()) }
    var pendingConfirm by remember { mutableStateOf<TitlePendingConfirm?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    val toast = rememberMarqueeToast()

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

    LaunchedEffect(signedIn.connection, normalizedType, tmdbId) {
        relatedRows = try {
            DiscoveryApi.getTitleRows(signedIn.api, normalizedType, tmdbId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Related titles are optional; the page works without them.
            emptyList()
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
            // Secondary information; the page works without it.
        }
    }

    val sseConnected by sessionManager.sseConnected.collectAsState()
    LaunchedEffect(signedIn.connection, sessionManager) {
        sessionManager.events.collect { event ->
            if (shouldRefreshExplore(event)) reloadTick++
        }
    }
    LaunchedEffect(signedIn.connection, sseConnected) {
        if (sseConnected) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            reloadTick++
        }
    }

    val view = titleView
    val notSetUp = if (view == null) notSetUpReason(error) else null
    when {
        loading && view == null -> {
            Box(modifier = stateModifier) { TvLoadingSkeleton(showHero = true, railCount = 2) }
            return
        }

        notSetUp != null -> {
            Box(modifier = stateModifier) {
                TvEmptyState(title = "Discover is not set up yet", message = notSetUp, actionLabel = "Go back", onAction = onBack)
            }
            return
        }

        view == null -> {
            Box(modifier = stateModifier) {
                Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg)) {
                    TvErrorState(
                        title = "Could not load title",
                        message = error?.let { describeApiError(it) } ?: "This title could not be found.",
                        onRetry = {
                            error = null
                            reloadTick++
                        },
                    )
                    TvSecondaryButton(label = "Back", icon = Icons.AutoMirrored.Rounded.ArrowBack, onClick = onBack)
                }
            }
            return
        }
    }
    val current: TitleView = view

    val card = current.card
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token
    val canRequest = card.canRequest(signedIn)
    val libraryId = card.libraryId?.takeIf { it.isNotBlank() }
    val requestable = current.seasons.filter { it.number > 0 }
    val art = HeroArt(
        backdrop = resolveArtwork(serverUrl, token, heroBackdropSrc(current.backdrop.ifBlank { card.backdrop }), 1280),
        poster = resolveArtwork(serverUrl, token, card.poster, 400),
    )
    val logo = current.logo.takeIf { it.isNotBlank() }?.let { resolveArtwork(serverUrl, token, it, 560) }
    val trailer = trailerKey(current.trailers)
    val openTrailer = rememberTrailerOpener { toast.show(it) }
    val requestState = userRequest?.let { resolveRequestState(it, canApprove = false) }
    val status = exploreCardStatus(card)
    val firstButton = remember { FocusRequester() }

    LaunchedEffect(card.tmdbId) {
        withFrameNanos { }
        try {
            firstButton.requestFocus()
        } catch (_: IllegalStateException) {
            // The page changed before focus could land.
        }
    }

    fun openInLibrary() {
        if (libraryId != null) {
            if (card.mediaType == "movie") onOpenMovie(libraryId) else onOpenSeries(libraryId)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        TitlePageLayout(
            art = art,
            heroHeight = 445.dp,
            hero = {
                MarqueeHeroInfo(
                    title = card.title,
                    logo = logo,
                    logoMaxHeight = 95.dp,
                    meta = listOfNotNull(
                        card.year?.takeIf { it > 0 }?.toString(),
                        if (card.mediaType == "movie") "Movie" else "Series",
                        card.genres.take(2).joinToString(", ").ifBlank { null },
                    ),
                    rating = card.rating.takeIf { it > 0.0 },
                    synopsis = card.overview.takeIf { it.isNotBlank() } ?: current.tagline.takeIf { it.isNotBlank() },
                    synopsisLines = 4,
                    context = when {
                        requestState != null -> ({
                            Text(
                                text = "Your request · ${requestState.status.label}" +
                                    (requestState.detail?.let { " · $it" } ?: " · ${formatRelativeOrDate(userRequest?.createdAt.orEmpty())}"),
                                style = Marquee.ContextText.copy(color = requestState.status.tone.color()),
                                maxLines = 2,
                            )
                        })
                        status != null -> ({
                            Text(status.label, style = Marquee.ContextText.copy(color = status.tone.color()), maxLines = 1)
                        })
                        libraryId == null -> ({
                            Text(
                                "Not in your library yet.",
                                style = Marquee.ContextText.copy(color = Marquee.Meta, fontWeight = FontWeight.Medium),
                            )
                        })
                        else -> null
                    },
                    actions = {
                        Row(horizontalArrangement = TitleButtonGap) {
                            val firstModifier = Modifier.focusRequester(firstButton)
                            when {
                                libraryId != null && card.mediaType == "movie" && card.libraryStatus == "available" -> {
                                    MarqueeButton("Play", { onPlay(PlaybackTarget.Movie(libraryId)) }, icon = Icons.Rounded.PlayArrow, modifier = firstModifier)
                                    MarqueeButton("Details", { openInLibrary() }, icon = Icons.AutoMirrored.Rounded.Article)
                                }
                                libraryId != null -> {
                                    MarqueeButton(
                                        if (card.mediaType == "movie") "Open in library" else "Episodes",
                                        { openInLibrary() },
                                        icon = Icons.AutoMirrored.Rounded.Article,
                                        modifier = firstModifier,
                                    )
                                    if (canRequest) MarqueeButton("Request", { pendingConfirm = TitlePendingConfirm.Request }, icon = Icons.Rounded.Add)
                                }
                                canRequest -> MarqueeButton(
                                    "Request",
                                    { pendingConfirm = TitlePendingConfirm.Request },
                                    icon = Icons.Rounded.Add,
                                    modifier = firstModifier,
                                )
                                requestState != null -> MarqueeButton(
                                    "Requested",
                                    { toast.show("Already requested. It shows up in your library when it is ready.") },
                                    icon = Icons.Rounded.Check,
                                    done = true,
                                    modifier = firstModifier,
                                )
                            }
                            if (trailer != null) {
                                MarqueeButton(
                                    "Trailer",
                                    { openTrailer(trailer) },
                                    icon = Icons.Rounded.Movie,
                                    modifier = if (libraryId == null && !canRequest && requestState == null) firstModifier else Modifier,
                                )
                            }
                            MarqueeIconButton(
                                icon = Icons.Rounded.MoreHoriz,
                                contentDescription = "More",
                                onClick = { menuOpen = true },
                                modifier = if (libraryId == null && !canRequest && requestState == null && trailer == null) firstModifier else Modifier,
                            )
                        }
                    },
                    modifier = Modifier
                        .padding(start = Marquee.Edge, top = 128.dp)
                        .width(500.dp),
                )
            },
            shelves = {
                castShelf(current.people, serverUrl, token)
                relatedRows.orEmpty().filter { it.cards.isNotEmpty() }.forEach { row ->
                    item(key = "related-${row.id}", contentType = "posters") {
                        MarqueeRow(title = row.title, gap = 12.dp, modifier = Modifier.shelfBackground()) {
                            items(row.cards, key = { "${row.id}-${it.mediaType}-${it.tmdbId}" }, contentType = { "poster" }) { rel ->
                                MarqueePosterCard(
                                    title = rel.title,
                                    poster = resolveArtwork(serverUrl, token, rel.poster, 240),
                                    kind = cardMediaKind(rel.mediaType),
                                    badge = if (rel.libraryStatus == "available") "In library" else null,
                                    onClick = { openExploreCard(signedIn, rel, onOpenMovie, onOpenSeries, onOpenExploreTitle) },
                                )
                            }
                        }
                    }
                }
                factsShelf(
                    listOf(
                        "Studio" to current.studio,
                        "Genres" to card.genres.joinToString(", "),
                        "Keywords" to current.keywords.take(6).joinToString(", "),
                    ),
                )
            },
        )
        MarqueeToastHost(toast)
    }

    if (menuOpen) {
        MarqueeActionSheet(
            title = card.title,
            subtitle = listOfNotNull(card.year?.takeIf { it > 0 }?.toString(), status?.label).joinToString(" · ").ifBlank { null },
            actions = buildList {
                if (libraryId != null) add(SheetAction("Open in library", { openInLibrary() }, icon = Icons.AutoMirrored.Rounded.Article))
                if (canRequest) add(SheetAction("Request", { pendingConfirm = TitlePendingConfirm.Request }, icon = Icons.Rounded.Add))
                if (canWriteLibrary && libraryId == null) {
                    add(SheetAction("Choose release", { pendingConfirm = TitlePendingConfirm.Manual }, icon = Icons.Rounded.Search, admin = true))
                }
            }.ifEmpty { listOf(SheetAction("Nothing else to do here", {}, enabled = false)) },
            onDismiss = { menuOpen = false },
        )
    }

    pendingConfirm?.let { choice ->
        val manual = choice == TitlePendingConfirm.Manual
        ExploreRequestSheet(
            signedIn = signedIn,
            card = card,
            manual = manual,
            seasons = if (manual) emptyList() else seasons,
            onRequested = { updated ->
                titleView = current.copy(card = updated)
                pendingConfirm = null
                reloadTick++
                val id = updated.libraryId
                if (manual && !id.isNullOrBlank()) {
                    if (card.mediaType == "movie") onOpenMovie(id) else onOpenSeries(id)
                } else if (!manual) {
                    toast.show("Requested ${card.title}. It shows up in your library when it is ready.")
                }
            },
            onDismiss = { pendingConfirm = null },
            extra = if (!manual && card.mediaType == "tv" && requestable.isNotEmpty()) {
                {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MarqueePill(
                            label = "All seasons",
                            icon = if (seasons.isEmpty()) Icons.Rounded.Check else null,
                            onClick = { seasons = emptyList() },
                        )
                        requestable.forEach { season ->
                            val n = season.number
                            MarqueePill(
                                label = "Season $n",
                                icon = if (n in seasons) Icons.Rounded.Check else null,
                                onClick = { seasons = if (n in seasons) seasons - n else (seasons + n).sorted() },
                            )
                        }
                    }
                }
            } else {
                null
            },
        )
    }
}
