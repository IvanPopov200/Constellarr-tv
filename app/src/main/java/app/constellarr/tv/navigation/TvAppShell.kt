package app.constellarr.tv.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.layout.wrapContentWidth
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.roundToInt
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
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
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.session.DownloadsCacheState
import app.constellarr.tv.core.session.SessionDataStore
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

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

private val CollapsedRailWidth = 72.dp
private val ExpandedRailWidth = 232.dp
private val ExpandedRailInnerItemWidth = ExpandedRailWidth - (ConstellarrSpace.Md * 2) - 1.dp
private val RailItemShape = RoundedCornerShape(ConstellarrRadius.Md)
private val RailSelectedContainer = Color.White.copy(alpha = 0.08f)
private const val RAIL_ANIM_MS = 150
private const val DETAIL_ENTER_MS = 100
private const val DETAIL_EXIT_MS = 80

private class FocusHandoffTracker {
    var pendingContentFocus: Boolean = false
    var contentHasFocus: Boolean = false
}

private fun NavDestination?.isTopLevelRailRoute(): Boolean =
    this == null ||
        hasRoute<HomeRoute>() ||
        hasRoute<LibraryRoute>() ||
        hasRoute<SearchRoute>() ||
        hasRoute<ExploreRoute>() ||
        hasRoute<DownloadsRoute>() ||
        hasRoute<AccountRoute>()

@Composable
fun ConstellarrTvRoot(
    sessionManager: SessionManager,
    audioPassthrough: Boolean,
    onAudioPassthroughChange: (Boolean) -> Unit,
) {
    val sessionState by sessionManager.state.collectAsState()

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
    audioPassthrough: Boolean,
    onAudioPassthroughChange: (Boolean) -> Unit,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val contentFocusRequester = remember { FocusRequester() }
    var contentFocusNonce by remember { mutableIntStateOf(0) }
    val focusTracker = remember { FocusHandoffTracker() }
    val shellScope = rememberCoroutineScope()

    val dataStore = remember(signedIn.connection) {
        SessionDataStore(
            api = signedIn.api,
            events = sessionManager.events,
            sseConnected = sessionManager.sseConnected,
            parentScope = shellScope,
            initialUser = signedIn.user,
        )
    }
    // Keep permissions visible synchronously before child LaunchedEffects run.
    dataStore.setUser(signedIn.user)

    LaunchedEffect(dataStore, signedIn.user) {
        dataStore.updateUser(signedIn.user)
    }

    DisposableEffect(dataStore) {
        onDispose { dataStore.close() }
    }

    LaunchedEffect(contentFocusNonce, backStackEntry) {
        if (!focusTracker.pendingContentFocus) return@LaunchedEffect
        // Wait for the incoming route to become active before requesting focus.
        backStackEntry?.lifecycle?.currentStateFlow?.first { it == Lifecycle.State.RESUMED }
        withFrameNanos { }
        repeat(24) { attempt ->
            if (!focusTracker.pendingContentFocus || focusTracker.contentHasFocus) {
                focusTracker.pendingContentFocus = false
                return@LaunchedEffect
            }
            val focused = try {
                contentFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
                false
            }
            if (focused) {
                focusTracker.pendingContentFocus = false
                return@LaunchedEffect
            }
            if (attempt < 4) {
                withFrameNanos { }
            } else {
                delay(40L)
            }
        }
        focusTracker.pendingContentFocus = false
    }

    val showRail = currentDestination.isTopLevelRailRoute()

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

    // Overlay layout: content stays at a fixed start inset (CollapsedRailWidth) so expanding
    // or collapsing the navigation rail never resizes or relayouts the active screen.
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = if (showRail) CollapsedRailWidth else 0.dp)
                .focusRequester(contentFocusRequester)
                .onFocusChanged { state ->
                    focusTracker.contentHasFocus = state.hasFocus
                    if (state.hasFocus) focusTracker.pendingContentFocus = false
                }
                .focusGroup(),
        ) {
            NavHost(
                navController = navController,
                startDestination = HomeRoute,
                modifier = Modifier.fillMaxSize(),
                enterTransition = {
                    if (initialState.destination.isTopLevelRailRoute() && targetState.destination.isTopLevelRailRoute()) {
                        EnterTransition.None
                    } else {
                        fadeIn(animationSpec = tween(durationMillis = DETAIL_ENTER_MS))
                    }
                },
                exitTransition = {
                    if (initialState.destination.isTopLevelRailRoute() && targetState.destination.isTopLevelRailRoute()) {
                        ExitTransition.None
                    } else {
                        fadeOut(animationSpec = tween(durationMillis = DETAIL_EXIT_MS))
                    }
                },
                popEnterTransition = {
                    if (initialState.destination.isTopLevelRailRoute() && targetState.destination.isTopLevelRailRoute()) {
                        EnterTransition.None
                    } else {
                        fadeIn(animationSpec = tween(durationMillis = DETAIL_ENTER_MS))
                    }
                },
                popExitTransition = {
                    if (initialState.destination.isTopLevelRailRoute() && targetState.destination.isTopLevelRailRoute()) {
                        ExitTransition.None
                    } else {
                        fadeOut(animationSpec = tween(durationMillis = DETAIL_EXIT_MS))
                    }
                },
            ) {
                composable<HomeRoute> {
                    HomeScreen(
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        dataStore = dataStore,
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
                        dataStore = dataStore,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                    )
                }

                composable<SearchRoute> {
                    SearchScreen(
                        signedIn = signedIn,
                        dataStore = dataStore,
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
                        dataStore = dataStore,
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
                        dataStore = dataStore,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                    )
                }

                composable<AccountRoute> {
                    val sseConnected by sessionManager.sseConnected.collectAsState()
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

        if (showRail) {
            val selectedDestination = when {
                currentDestination?.hasRoute<SearchRoute>() == true -> TopDestination.Search
                currentDestination?.hasRoute<LibraryRoute>() == true -> TopDestination.Library
                currentDestination?.hasRoute<ExploreRoute>() == true -> TopDestination.Explore
                currentDestination?.hasRoute<DownloadsRoute>() == true -> TopDestination.Downloads
                currentDestination?.hasRoute<AccountRoute>() == true -> null
                else -> TopDestination.Home
            }
            TvNavigationRailOverlay(
                destinations = visibleDestinations,
                selectedDestination = selectedDestination,
                downloadsStateFlow = dataStore.downloads,
                sseConnectedFlow = sessionManager.sseConnected,
                accountSelected = currentDestination?.hasRoute<AccountRoute>() == true,
                accountLabel = signedIn.user?.name?.takeIf { it.isNotBlank() } ?: "Account",
                onSelectDestination = { dest ->
                    navigateTop(dest.route)
                    focusTracker.pendingContentFocus = true
                    contentFocusNonce++
                },
                onSelectAccount = {
                    navigateTop(AccountRoute)
                    focusTracker.pendingContentFocus = true
                    contentFocusNonce++
                },
                onRailItemFocused = {
                    focusTracker.pendingContentFocus = false
                },
                onExitRailRight = {
                    focusTracker.pendingContentFocus = false
                    try {
                        contentFocusRequester.requestFocus()
                    } catch (_: IllegalStateException) {
                        false
                    }
                },
            )
        }
    }
}

@Composable
private fun TvNavigationRailOverlay(
    destinations: List<TopDestination>,
    selectedDestination: TopDestination?,
    downloadsStateFlow: StateFlow<DownloadsCacheState>,
    sseConnectedFlow: StateFlow<Boolean>,
    accountSelected: Boolean,
    accountLabel: String,
    onSelectDestination: (TopDestination) -> Unit,
    onSelectAccount: () -> Unit,
    onRailItemFocused: () -> Unit,
    onExitRailRight: () -> Boolean,
) {
    val downloadsState by downloadsStateFlow.collectAsState()
    val sseConnected by sseConnectedFlow.collectAsState()
    var railHasFocus by remember { mutableStateOf(false) }
    val itemFocusRequesters = remember { TopDestination.entries.associateWith { FocusRequester() } }
    val accountFocusRequester = remember { FocusRequester() }
    val expandProgressState = animateFloatAsState(
        targetValue = if (railHasFocus) 1f else 0f,
        animationSpec = tween(durationMillis = RAIL_ANIM_MS, easing = FastOutSlowInEasing),
        label = "tvRailExpand",
    )

    Box(modifier = Modifier.fillMaxSize()) {
        // Scrim drawn strictly in the draw phase so the underlying screen never recomposes.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = CollapsedRailWidth)
                .drawBehind {
                    val alpha = expandProgressState.value * 0.48f
                    if (alpha > 0.001f) {
                        drawRect(Color.Black.copy(alpha = alpha))
                    }
                },
        )

        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .layout { measurable, constraints ->
                    val collapsedPx = CollapsedRailWidth.toPx()
                    val expandedPx = ExpandedRailWidth.toPx()
                    val targetWidthPx = (collapsedPx + (expandedPx - collapsedPx) * expandProgressState.value)
                        .roundToInt()
                        .coerceIn(constraints.minWidth, constraints.maxWidth)
                    val placeable = measurable.measure(
                        constraints.copy(minWidth = targetWidthPx, maxWidth = targetWidthPx),
                    )
                    layout(placeable.width, placeable.height) {
                        placeable.placeRelative(0, 0)
                    }
                }
                .fillMaxHeight()
                .background(ConstellarrColors.Inset)
                .focusProperties {
                    onEnter = {
                        val target = when {
                            accountSelected -> accountFocusRequester
                            selectedDestination != null -> itemFocusRequesters[selectedDestination]
                            else -> null
                        }
                        if (target != null) {
                            try {
                                target.requestFocus()
                            } catch (_: IllegalStateException) {
                                // Destination item not attached yet; fall back to default entry.
                            }
                        }
                    }
                }
                .focusGroup()
                .onFocusChanged { railHasFocus = it.hasFocus }
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                        onExitRailRight()
                    } else {
                        false
                    }
                },
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(vertical = ConstellarrSpace.OverscanVertical, horizontal = ConstellarrSpace.Md),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clipToBounds(),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Row(
                        modifier = Modifier
                            .wrapContentWidth(align = Alignment.Start, unbounded = true)
                            .width(ExpandedRailInnerItemWidth)
                            .padding(horizontal = 12.dp, vertical = ConstellarrSpace.Xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                    ) {
                        ConstellarrBrandMark(
                            modifier = Modifier.size(22.dp),
                            color = ConstellarrColors.Foreground,
                        )
                        Text(
                            text = "Constellarr",
                            style = ConstellarrType.Section.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.3).sp,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.graphicsLayer {
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                                alpha = ((expandProgressState.value - 0.15f) / 0.85f).coerceIn(0f, 1f)
                            },
                        )
                    }
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    destinations.forEach { destination ->
                        val badgeCount = if (destination == TopDestination.Downloads) {
                            downloadsState.activeDownloadCount
                        } else {
                            0
                        }
                        RailItem(
                            icon = destination.icon,
                            label = destination.label,
                            selected = selectedDestination == destination,
                            expandProgress = expandProgressState,
                            badgeCount = badgeCount,
                            onFocused = onRailItemFocused,
                            onClick = { onSelectDestination(destination) },
                            modifier = Modifier.focusRequester(itemFocusRequesters.getValue(destination)),
                        )
                    }
                }

                AccountRailItem(
                    name = accountLabel,
                    selected = accountSelected,
                    expandProgress = expandProgressState,
                    sseConnected = sseConnected,
                    onFocused = onRailItemFocused,
                    onClick = onSelectAccount,
                    modifier = Modifier.focusRequester(accountFocusRequester),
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
}

@Composable
private fun RailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    expandProgress: State<Float>,
    badgeCount: Int = 0,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val contentColor = when {
        focused -> ConstellarrColors.PrimaryForeground
        selected -> ConstellarrColors.Foreground
        else -> ConstellarrColors.MutedForeground
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .onFocusChanged { state ->
                if (!focused && state.isFocused) onFocused()
                focused = state.isFocused
            },
        shape = ClickableSurfaceDefaults.shape(shape = RailItemShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) RailSelectedContainer else Color.Transparent,
            contentColor = contentColor,
            focusedContainerColor = ConstellarrColors.Primary,
            focusedContentColor = ConstellarrColors.PrimaryForeground,
            pressedContainerColor = ConstellarrColors.Primary.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.PrimaryForeground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            border = if (selected) {
                Border(BorderStroke(1.dp, ConstellarrColors.Border), shape = RailItemShape)
            } else {
                Border.None
            },
            focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = RailItemShape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .wrapContentWidth(align = Alignment.Start, unbounded = true)
                    .width(ExpandedRailInnerItemWidth)
                    .fillMaxHeight()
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
                    if (badgeCount > 0) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .align(Alignment.TopEnd)
                                .graphicsLayer {
                                    compositingStrategy = CompositingStrategy.ModulateAlpha
                                    alpha = (1f - expandProgress.value * 2f).coerceIn(0f, 1f)
                                }
                                .clip(CircleShape)
                                .background(ConstellarrColors.Signal),
                        )
                    }
                }
                Text(
                    text = label,
                    style = ConstellarrType.Label.copy(
                        color = contentColor,
                        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            alpha = ((expandProgress.value - 0.15f) / 0.85f).coerceIn(0f, 1f)
                        },
                )
                if (badgeCount > 0) {
                    Text(
                        text = badgeCount.toString(),
                        style = ConstellarrType.Figures.copy(
                            color = if (focused) ConstellarrColors.PrimaryForeground else ConstellarrColors.Signal,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        modifier = Modifier.graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            alpha = ((expandProgress.value - 0.25f) / 0.75f).coerceIn(0f, 1f)
                        },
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
    expandProgress: State<Float>,
    sseConnected: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val contentColor = when {
        focused -> ConstellarrColors.PrimaryForeground
        selected -> ConstellarrColors.Foreground
        else -> ConstellarrColors.MutedForeground
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .onFocusChanged { state ->
                if (!focused && state.isFocused) onFocused()
                focused = state.isFocused
            },
        shape = ClickableSurfaceDefaults.shape(shape = RailItemShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) RailSelectedContainer else Color.Transparent,
            contentColor = contentColor,
            focusedContainerColor = ConstellarrColors.Primary,
            focusedContentColor = ConstellarrColors.PrimaryForeground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(BorderStroke(2.dp, Color.White), shape = RailItemShape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds(),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .wrapContentWidth(align = Alignment.Start, unbounded = true)
                    .width(ExpandedRailInnerItemWidth)
                    .fillMaxHeight()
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
                Text(
                    text = name,
                    style = ConstellarrType.Label.copy(
                        color = contentColor,
                        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer {
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = ((expandProgress.value - 0.15f) / 0.85f).coerceIn(0f, 1f)
                    },
                )
            }
        }
    }
}
