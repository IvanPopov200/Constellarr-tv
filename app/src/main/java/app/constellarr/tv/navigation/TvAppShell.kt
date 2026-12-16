package app.constellarr.tv.navigation

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import kotlinx.coroutines.flow.first
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import app.constellarr.tv.core.api.DownloadsApi
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.ConstellarrBrandMark
import app.constellarr.tv.core.ui.TvAvatar
import app.constellarr.tv.feature.downloads.DownloadsScreen
import app.constellarr.tv.feature.explore.ExploreScreen
import app.constellarr.tv.feature.explore.ExploreTitleScreen
import app.constellarr.tv.feature.explore.RequestsScreen
import app.constellarr.tv.feature.home.HomeScreen
import app.constellarr.tv.feature.library.LibraryScreen
import app.constellarr.tv.feature.library.MovieDetailScreen
import app.constellarr.tv.feature.library.SeriesDetailScreen
import app.constellarr.tv.feature.onboarding.AccountScreen
import app.constellarr.tv.feature.onboarding.ConnectScreen
import app.constellarr.tv.feature.player.PlayerScreen
import app.constellarr.tv.feature.search.SearchScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

private enum class TopDestination(
    val label: String,
    val icon: ImageVector,
    val route: Any,
) {
    Search("Search", Icons.Rounded.Search, SearchRoute),
    Home("Home", Icons.Rounded.Home, HomeRoute),
    Library("Library", Icons.Rounded.VideoLibrary, LibraryRoute),
    Explore("Explore", Icons.Rounded.Explore, ExploreRoute),
    Downloads("Downloads", Icons.Rounded.Download, DownloadsRoute),
}

private val ACTIVE_DOWNLOAD_STATES = setOf("queued", "downloading", "verifying", "repairing", "extracting", "metadata", "checking")

@Composable
fun ConstellarrTvRoot(
    sessionManager: SessionManager,
    audioPassthrough: Boolean,
    onAudioPassthroughChange: (Boolean) -> Unit,
) {
    val sessionState by sessionManager.state.collectAsState()
    val sseConnected by sessionManager.sseConnected.collectAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background),
    ) {
        when (val state = sessionState) {
            SessionState.Loading -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = ConstellarrColors.Foreground,
                        strokeWidth = 3.dp,
                    )
                }
            }

            is SessionState.SignedOut -> {
                ConnectScreen(
                    sessionManager = sessionManager,
                    savedProblem = state.savedProblem,
                )
            }

            is SessionState.SignedIn -> {
                SignedInShell(
                    signedIn = state,
                    sessionManager = sessionManager,
                    sseConnected = sseConnected,
                    audioPassthrough = audioPassthrough,
                    onAudioPassthroughChange = onAudioPassthroughChange,
                )
            }
        }
    }
}

@Composable
private fun SignedInShell(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    sseConnected: Boolean,
    audioPassthrough: Boolean,
    onAudioPassthroughChange: (Boolean) -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val contentFocusRequester = remember { FocusRequester() }
    var contentFocusNonce by remember { mutableIntStateOf(0) }
    var pendingContentFocus by remember { mutableStateOf(false) }
    var contentHasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(contentFocusNonce, backStackEntry) {
        if (!pendingContentFocus) return@LaunchedEffect
        // The outgoing screen can still accept focus until its transition finishes.
        backStackEntry?.lifecycle?.currentStateFlow?.first { it == Lifecycle.State.RESUMED }
        withFrameNanos { }
        repeat(20) {
            if (!pendingContentFocus || contentHasFocus) {
                pendingContentFocus = false
                return@LaunchedEffect
            }
            val focused = try {
                contentFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
                false
            }
            if (focused) {
                pendingContentFocus = false
                return@LaunchedEffect
            }
            delay(100L)
        }
        pendingContentFocus = false
    }

    val showRail = currentDestination == null ||
        currentDestination.hasRoute<HomeRoute>() ||
        currentDestination.hasRoute<LibraryRoute>() ||
        currentDestination.hasRoute<SearchRoute>() ||
        currentDestination.hasRoute<ExploreRoute>() ||
        currentDestination.hasRoute<DownloadsRoute>() ||
        currentDestination.hasRoute<AccountRoute>()

    val canExplore = signedIn.user == null ||
        sessionManager.can(Permissions.LIBRARY_READ) ||
        sessionManager.can(Permissions.REQUESTS_READ) ||
        sessionManager.can(Permissions.REQUESTS_WRITE)
    val canDownloads = signedIn.user == null || sessionManager.can(Permissions.DOWNLOADS_READ)

    var activeDownloadCount by remember(signedIn.connection) { mutableIntStateOf(0) }
    var badgeReloadTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(signedIn.connection, signedIn.user, canDownloads, badgeReloadTick) {
        if (signedIn.user == null || !canDownloads) {
            activeDownloadCount = 0
            return@LaunchedEffect
        }
        try {
            val (usenet, torrents) = coroutineScope {
                val u = async { DownloadsApi.listDownloads(signedIn.api) }
                val t = async { DownloadsApi.listTorrents(signedIn.api) }
                u.await() to t.await()
            }
            activeDownloadCount = usenet.count { it.status in ACTIVE_DOWNLOAD_STATES } +
                torrents.count { it.status in ACTIVE_DOWNLOAD_STATES }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Badge is advisory; keep last count on transient failures.
        }
    }

    LaunchedEffect(signedIn.connection, canDownloads) {
        if (!canDownloads) return@LaunchedEffect
        sessionManager.events.collect { event ->
            if (event is ServerEvent.Resync ||
                (event is ServerEvent.TopicChanged && (event.topic == "downloads" || event.topic == "torrents"))
            ) {
                badgeReloadTick++
            }
        }
    }

    LaunchedEffect(signedIn.connection, signedIn.user, canDownloads, sseConnected) {
        if (sseConnected || signedIn.user == null || !canDownloads) return@LaunchedEffect
        while (true) {
            delay(15_000L)
            badgeReloadTick++
        }
    }

    val visibleDestinations = remember(canExplore, canDownloads) {
        buildList {
            add(TopDestination.Search)
            add(TopDestination.Home)
            add(TopDestination.Library)
            if (canExplore) add(TopDestination.Explore)
            if (canDownloads) add(TopDestination.Downloads)
        }
    }

    fun navigateTop(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun openPlayer(target: PlaybackTarget) {
        when (target) {
            is PlaybackTarget.Movie -> navController.navigate(PlayerMovieRoute(target.id))
            is PlaybackTarget.Episode -> navController.navigate(
                PlayerEpisodeRoute(target.seriesId, target.episodeId),
            )
        }
    }

    Row(modifier = Modifier.fillMaxSize()) {
        if (showRail) {
            TvNavigationRail(
                destinations = visibleDestinations,
                selectedRoute = { dest ->
                    when (dest) {
                        TopDestination.Search -> currentDestination?.hasRoute<SearchRoute>() == true
                        TopDestination.Home -> currentDestination == null || currentDestination.hasRoute<HomeRoute>()
                        TopDestination.Library -> currentDestination?.hasRoute<LibraryRoute>() == true
                        TopDestination.Explore -> currentDestination?.hasRoute<ExploreRoute>() == true
                        TopDestination.Downloads -> currentDestination?.hasRoute<DownloadsRoute>() == true
                    }
                },
                downloadsBadgeCount = activeDownloadCount,
                accountSelected = currentDestination?.hasRoute<AccountRoute>() == true,
                accountLabel = signedIn.user?.name?.takeIf { it.isNotBlank() } ?: "Account",
                sseConnected = sseConnected,
                onSelectDestination = { dest ->
                    navigateTop(dest.route)
                    pendingContentFocus = true
                    contentFocusNonce++
                },
                onSelectAccount = {
                    navigateTop(AccountRoute)
                    pendingContentFocus = true
                    contentFocusNonce++
                },
                onRailItemFocused = {
                    pendingContentFocus = false
                },
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .focusRequester(contentFocusRequester)
                .onFocusChanged { state ->
                    contentHasFocus = state.hasFocus
                    if (state.hasFocus) pendingContentFocus = false
                }
                .focusGroup(),
        ) {
            NavHost(
                navController = navController,
                startDestination = HomeRoute,
                modifier = Modifier.fillMaxSize(),
            ) {
                composable<HomeRoute> {
                    HomeScreen(
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onPlay = ::openPlayer,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                        onOpenExploreTitle = { type, tmdbId ->
                            navController.navigate(ExploreTitleRoute(type, tmdbId))
                        },
                        onNavigateLibrary = { navigateTop(LibraryRoute) },
                        onNavigateExplore = { navigateTop(ExploreRoute) },
                        onNavigateDownloads = { navigateTop(DownloadsRoute) },
                    )
                }

                composable<LibraryRoute> {
                    LibraryScreen(
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                    )
                }

                composable<SearchRoute> {
                    SearchScreen(
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                        onOpenExploreTitle = { type, tmdbId ->
                            navController.navigate(ExploreTitleRoute(type, tmdbId))
                        },
                    )
                }

                composable<ExploreRoute> {
                    ExploreScreen(
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                        onOpenExploreTitle = { type, tmdbId ->
                            navController.navigate(ExploreTitleRoute(type, tmdbId))
                        },
                        onOpenRequests = { navController.navigate(RequestsRoute) },
                    )
                }

                composable<DownloadsRoute> {
                    DownloadsScreen(
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                    )
                }

                composable<AccountRoute> {
                    AccountScreen(
                        sessionManager = sessionManager,
                        signedIn = signedIn,
                        sseConnected = sseConnected,
                        audioPassthrough = audioPassthrough,
                        onAudioPassthroughChange = onAudioPassthroughChange,
                    )
                }

                composable<MovieDetailRoute> { entry ->
                    val route = entry.toRoute<MovieDetailRoute>()
                    MovieDetailScreen(
                        movieId = route.movieId,
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onPlay = ::openPlayer,
                        onBack = { navController.popBackStack() },
                    )
                }

                composable<SeriesDetailRoute> { entry ->
                    val route = entry.toRoute<SeriesDetailRoute>()
                    SeriesDetailScreen(
                        seriesId = route.seriesId,
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onPlay = ::openPlayer,
                        onBack = { navController.popBackStack() },
                    )
                }

                composable<ExploreTitleRoute> { entry ->
                    val route = entry.toRoute<ExploreTitleRoute>()
                    ExploreTitleScreen(
                        mediaType = route.mediaType,
                        tmdbId = route.tmdbId,
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onPlay = ::openPlayer,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                        onOpenExploreTitle = { type, tmdbId ->
                            navController.navigate(ExploreTitleRoute(type, tmdbId))
                        },
                        onBack = { navController.popBackStack() },
                    )
                }

                composable<RequestsRoute> {
                    RequestsScreen(
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                        onOpenExploreTitle = { type, tmdbId ->
                            navController.navigate(ExploreTitleRoute(type, tmdbId))
                        },
                        onBack = { navController.popBackStack() },
                    )
                }

                composable<PlayerMovieRoute> { entry ->
                    val route = entry.toRoute<PlayerMovieRoute>()
                    PlayerScreen(
                        target = PlaybackTarget.Movie(route.movieId),
                        signedIn = signedIn,
                        audioPassthrough = audioPassthrough,
                        onPlayNextEpisode = { _, _ -> },
                        onClose = { navController.popBackStack() },
                    )
                }

                composable<PlayerEpisodeRoute> { entry ->
                    val route = entry.toRoute<PlayerEpisodeRoute>()
                    PlayerScreen(
                        target = PlaybackTarget.Episode(route.seriesId, route.episodeId),
                        signedIn = signedIn,
                        audioPassthrough = audioPassthrough,
                        onPlayNextEpisode = { seriesId, nextEpisodeId ->
                            navController.navigate(PlayerEpisodeRoute(seriesId, nextEpisodeId)) {
                                popUpTo<PlayerEpisodeRoute> { inclusive = true }
                            }
                        },
                        onClose = { navController.popBackStack() },
                    )
                }
            }
        }
    }
}

@Composable
private fun TvNavigationRail(
    destinations: List<TopDestination>,
    selectedRoute: (TopDestination) -> Boolean,
    downloadsBadgeCount: Int,
    accountSelected: Boolean,
    accountLabel: String,
    sseConnected: Boolean,
    onSelectDestination: (TopDestination) -> Unit,
    onSelectAccount: () -> Unit,
    onRailItemFocused: () -> Unit,
) {
    var railHasFocus by remember { mutableStateOf(false) }
    val width by animateDpAsState(
        targetValue = if (railHasFocus) 232.dp else 72.dp,
        label = "tvRailWidth",
    )

    Row(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .background(ConstellarrColors.Inset)
            .onFocusChanged { railHasFocus = it.hasFocus },
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(vertical = ConstellarrSpace.OverscanVertical, horizontal = ConstellarrSpace.Md),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = ConstellarrSpace.Xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                ConstellarrBrandMark(
                    modifier = Modifier.size(22.dp),
                    color = ConstellarrColors.Foreground,
                )
                if (railHasFocus) {
                    Text(
                        text = "Constellarr",
                        style = ConstellarrType.Section.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.3).sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                destinations.forEach { destination ->
                    val badgeCount = if (destination == TopDestination.Downloads) downloadsBadgeCount else 0
                    RailItem(
                        icon = destination.icon,
                        label = destination.label,
                        selected = selectedRoute(destination),
                        expanded = railHasFocus,
                        badgeCount = badgeCount,
                        onFocused = onRailItemFocused,
                        onClick = { onSelectDestination(destination) },
                    )
                }
            }

            AccountRailItem(
                name = accountLabel,
                selected = accountSelected,
                expanded = railHasFocus,
                sseConnected = sseConnected,
                onFocused = onRailItemFocused,
                onClick = onSelectAccount,
            )
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(ConstellarrColors.Border),
        )
    }
}

@Composable
private fun RailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    expanded: Boolean,
    badgeCount: Int = 0,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(ConstellarrRadius.Md)
    val contentColor = when {
        focused -> ConstellarrColors.PrimaryForeground
        selected -> ConstellarrColors.Foreground
        else -> ConstellarrColors.MutedForeground
    }

    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .onFocusChanged { state ->
                if (!focused && state.isFocused) onFocused()
                focused = state.isFocused
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color.White.copy(alpha = 0.08f) else Color.Transparent,
            contentColor = contentColor,
            focusedContainerColor = ConstellarrColors.Primary,
            focusedContentColor = ConstellarrColors.PrimaryForeground,
            pressedContainerColor = ConstellarrColors.Primary.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.PrimaryForeground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            border = if (selected) {
                Border(BorderStroke(1.dp, ConstellarrColors.Border), shape = shape)
            } else {
                Border.None
            },
            focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        ) {
            Box {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
                if (!expanded && badgeCount > 0) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .align(Alignment.TopEnd)
                            .clip(CircleShape)
                            .background(ConstellarrColors.Signal),
                    )
                }
            }
            if (expanded) {
                Text(
                    text = label,
                    style = ConstellarrType.Label.copy(
                        color = contentColor,
                        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (badgeCount > 0) {
                    Text(
                        text = badgeCount.toString(),
                        style = ConstellarrType.Figures.copy(
                            color = if (focused) ConstellarrColors.PrimaryForeground else ConstellarrColors.Signal,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun AccountRailItem(
    name: String,
    selected: Boolean,
    expanded: Boolean,
    sseConnected: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(ConstellarrRadius.Md)
    val contentColor = when {
        focused -> ConstellarrColors.PrimaryForeground
        selected -> ConstellarrColors.Foreground
        else -> ConstellarrColors.MutedForeground
    }

    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .onFocusChanged { state ->
                if (!focused && state.isFocused) onFocused()
                focused = state.isFocused
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color.White.copy(alpha = 0.08f) else Color.Transparent,
            contentColor = contentColor,
            focusedContainerColor = ConstellarrColors.Primary,
            focusedContentColor = ConstellarrColors.PrimaryForeground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        ) {
            Box {
                TvAvatar(
                    name = name,
                    size = 28.dp,
                    containerColor = if (focused) ConstellarrColors.PrimaryForeground.copy(alpha = 0.14f) else ConstellarrColors.Raised,
                    contentColor = contentColor,
                )
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .align(Alignment.BottomEnd)
                        .clip(CircleShape)
                        .background(if (sseConnected) ConstellarrColors.Success else ConstellarrColors.Signal),
                )
            }
            if (expanded) {
                Text(
                    text = name,
                    style = ConstellarrType.Label.copy(
                        color = contentColor,
                        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
