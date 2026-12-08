package app.constellarr.tv.navigation

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.tv.material3.Text
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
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
                accountSelected = currentDestination?.hasRoute<AccountRoute>() == true,
                accountLabel = signedIn.user?.name?.takeIf { it.isNotBlank() } ?: "Account",
                sseConnected = sseConnected,
                onSelectDestination = { navigateTop(it.route) },
                onSelectAccount = { navigateTop(AccountRoute) },
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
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
    accountSelected: Boolean,
    accountLabel: String,
    sseConnected: Boolean,
    onSelectDestination: (TopDestination) -> Unit,
    onSelectAccount: () -> Unit,
) {
    var railHasFocus by remember { mutableStateOf(false) }
    val width by animateDpAsState(
        targetValue = if (railHasFocus) 224.dp else 76.dp,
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
                    .padding(horizontal = ConstellarrSpace.Sm, vertical = ConstellarrSpace.Xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(ConstellarrRadius.Md))
                        .background(ConstellarrColors.Card)
                        .border(1.dp, ConstellarrColors.BorderStrong, RoundedCornerShape(ConstellarrRadius.Md)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(ConstellarrColors.Signal),
                    )
                }
                if (railHasFocus) {
                    Text(
                        text = "Constellarr",
                        style = ConstellarrType.Section.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            ) {
                destinations.forEach { destination ->
                    RailItem(
                        icon = destination.icon,
                        label = destination.label,
                        selected = selectedRoute(destination),
                        expanded = railHasFocus,
                        onClick = { onSelectDestination(destination) },
                    )
                }
            }

            RailItem(
                icon = Icons.Rounded.AccountCircle,
                label = accountLabel,
                selected = accountSelected,
                expanded = railHasFocus,
                statusDotColor = if (sseConnected) ConstellarrColors.Success else ConstellarrColors.Signal,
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
    statusDotColor: Color? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(ConstellarrRadius.Lg)
    val background = when {
        focused -> ConstellarrColors.Primary
        selected -> ConstellarrColors.Raised
        else -> Color.Transparent
    }
    val contentColor = when {
        focused -> ConstellarrColors.PrimaryForeground
        selected -> ConstellarrColors.Foreground
        else -> ConstellarrColors.MutedForeground
    }
    val border = if (selected && !focused) {
        BorderStroke(1.dp, ConstellarrColors.BorderStrong)
    } else {
        null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(shape)
            .background(background)
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
    ) {
        Box {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(22.dp),
            )
            if (statusDotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .align(Alignment.BottomEnd)
                        .clip(CircleShape)
                        .background(statusDotColor),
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
            )
        }
    }
}
