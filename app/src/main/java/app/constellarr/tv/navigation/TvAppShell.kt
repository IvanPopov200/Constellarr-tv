package app.constellarr.tv.navigation

import android.os.SystemClock
import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.focus.focusRestorer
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
import app.constellarr.tv.core.api.PlayStart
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
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.LocalShellFocus
import app.constellarr.tv.core.ui.MarqueeTab
import app.constellarr.tv.core.ui.ShellFocus
import app.constellarr.tv.core.ui.avatarInitials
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
    val route: Any,
) {
    Home("Home", HomeRoute),
    Movies("Movies", LibraryRoute("movie")),
    Shows("Shows", LibraryRoute("tv")),
    Discover("Discover", ExploreRoute),
    Downloads("Downloads", DownloadsRoute),
    Search("", SearchRoute),
}

private const val DETAIL_ENTER_MS = 100
private const val DETAIL_EXIT_MS = 80

// Moving along the tab bar opens each tab once focus rests on it this long, so passing over a tab
// on the way to another does not build its screen.
private const val TAB_FOLLOW_DELAY_MS = 160L
private const val UP_INTO_BAR_MS = 400L
private const val LAST_PLAYED_EPISODE_KEY = "lastPlayedEpisodeId"

private class FocusHandoffTracker {
    var pendingContentFocus: Boolean = true
    var contentHasFocus: Boolean = false

    // The viewer has been in this tab's screen since it opened, so Down from the bar returns to
    // where they were rather than to the screen's entry point.
    var contentVisited: Boolean = false

    // When Up was last pressed. Focus that reaches the bar right after it was moved there by the
    // viewer; focus that falls into the bar when a screen's focused item goes away was not.
    var upPressedAt: Long = 0L
}

private fun FocusRequester.tryRequestFocus(): Boolean = try {
    requestFocus()
} catch (_: IllegalStateException) {
    false
}

private fun NavDestination?.isTopLevelRoute(): Boolean =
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
    val shellFocus = remember { ShellFocus() }
    val barHasFocus = shellFocus.barHasFocus
    val barFocusRequester = remember { FocusRequester() }
    val tabRequesters = remember { TopDestination.entries.associateWith { FocusRequester() } }
    val accountRequester = remember { FocusRequester() }
    // The tab focus rests on, opened once focus has stayed there for TAB_FOLLOW_DELAY_MS.
    var pendingTab by remember { mutableStateOf<Any?>(null) }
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
        repeat(75) { attempt ->
            if (!focusTracker.pendingContentFocus || focusTracker.contentHasFocus) {
                focusTracker.pendingContentFocus = false
                return@LaunchedEffect
            }
            val focused = shellFocus.entry?.tryRequestFocus() == true ||
                contentFocusRequester.tryRequestFocus()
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

    val showTopBar = currentDestination.isTopLevelRoute()

    val canExplore = signedIn.user == null ||
        sessionManager.can(Permissions.LIBRARY_READ) ||
        sessionManager.can(Permissions.REQUESTS_READ) ||
        sessionManager.can(Permissions.REQUESTS_WRITE)
    val canLibrary = signedIn.user == null || sessionManager.can(Permissions.LIBRARY_READ)
    val canDownloads = signedIn.user == null || sessionManager.can(Permissions.DOWNLOADS_READ)

    val visibleDestinations = remember(canExplore, canDownloads, canLibrary) {
        buildList {
            add(TopDestination.Home)
            if (canLibrary) {
                add(TopDestination.Movies)
                add(TopDestination.Shows)
            }
            if (canExplore) add(TopDestination.Discover)
            if (canDownloads) add(TopDestination.Downloads)
            add(TopDestination.Search)
        }
    }

    fun isCurrentTop(route: Any): Boolean {
        val entry = navController.currentBackStackEntry ?: return route == HomeRoute
        if (!entry.destination.hasRoute(route::class)) return false
        return route !is LibraryRoute || entry.toRoute<LibraryRoute>().kind == route.kind
    }

    // focusContent is false when the tab bar opens the tab: focus stays in the bar until Down.
    fun navigateTop(route: Any, focusContent: Boolean = true) {
        pendingTab = null
        navController.navigate(route) {
            popUpTo(navController.graph.id) {
                inclusive = true
            }
            launchSingleTop = true
        }
        focusTracker.contentVisited = false
        focusTracker.pendingContentFocus = focusContent
        if (focusContent) contentFocusNonce++
    }

    LaunchedEffect(pendingTab) {
        val route = pendingTab ?: return@LaunchedEffect
        delay(TAB_FOLLOW_DELAY_MS)
        if (shellFocus.barHasFocus && !isCurrentTop(route)) {
            navigateTop(route, focusContent = false)
        }
        pendingTab = null
    }

    fun onTabFocused(route: Any) {
        focusTracker.pendingContentFocus = false
        pendingTab = if (isCurrentTop(route)) null else route
    }

    // Down (or OK) in the tab bar: into the tab's screen, where the viewer last was in it, or at the
    // place the screen registered as its entry.
    fun enterContentFromBar(): Boolean {
        val pending = pendingTab
        if (pending != null && !isCurrentTop(pending)) {
            navigateTop(pending, focusContent = true)
            return true
        }
        pendingTab = null
        focusTracker.pendingContentFocus = false
        if (focusTracker.contentVisited && contentFocusRequester.tryRequestFocus()) return true
        return shellFocus.entry?.tryRequestFocus() == true || contentFocusRequester.tryRequestFocus()
    }

    fun selectFromBar(route: Any) {
        if (isCurrentTop(route)) {
            enterContentFromBar()
        } else {
            navigateTop(route, focusContent = true)
        }
    }

    fun focusTopBar(): Boolean = barFocusRequester.tryRequestFocus()

    val onHome = currentDestination == null || currentDestination.hasRoute<HomeRoute>()
    val onNonHomeTopRoute = showTopBar && !onHome
    // Back from a tab's content returns Home; Back on Home's content lifts focus to the tab bar;
    // Back in the tab bar moves to the Home tab, and from there leaves the app.
    BackHandler(enabled = onNonHomeTopRoute && !barHasFocus) {
        navigateTop(HomeRoute)
    }
    BackHandler(enabled = showTopBar && onHome && !barHasFocus) {
        shellFocus.viewerInBar = true
        focusTopBar()
    }
    BackHandler(enabled = showTopBar && barHasFocus && (!onHome || pendingTab != null)) {
        if (!tabRequesters.getValue(TopDestination.Home).tryRequestFocus()) navigateTop(HomeRoute)
    }

    fun openPlayer(target: PlaybackTarget, startSeconds: Double? = null) {
        val start = startSeconds ?: -1.0
        when (target) {
            is PlaybackTarget.Movie -> navController.navigate(PlayerMovieRoute(target.id, start))
            is PlaybackTarget.Episode -> navController.navigate(
                PlayerEpisodeRoute(target.seriesId, target.episodeId, start),
            )
        }
    }
    val playDefault: (PlaybackTarget) -> Unit = { openPlayer(it) }
    val playFrom: (PlaybackTarget, Double?) -> Unit = { target, start -> openPlayer(target, start) }

    // The tab bar floats over full-bleed content, so the ambient backdrop runs under it.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.key == Key.DirectionUp && event.type == KeyEventType.KeyDown) {
                    focusTracker.upPressedAt = SystemClock.uptimeMillis()
                }
                false
            },
    ) {
        CompositionLocalProvider(LocalShellFocus provides shellFocus) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(contentFocusRequester)
                .onFocusChanged { state ->
                    focusTracker.contentHasFocus = state.hasFocus
                    if (state.hasFocus) {
                        focusTracker.pendingContentFocus = false
                        focusTracker.contentVisited = true
                    }
                }
                .focusRestorer()
                .focusGroup(),
        ) {
            NavHost(
                navController = navController,
                startDestination = HomeRoute,
                modifier = Modifier.fillMaxSize(),
                enterTransition = {
                    if (initialState.destination.isTopLevelRoute() && targetState.destination.isTopLevelRoute()) {
                        EnterTransition.None
                    } else {
                        fadeIn(animationSpec = tween(durationMillis = DETAIL_ENTER_MS))
                    }
                },
                exitTransition = {
                    if (initialState.destination.isTopLevelRoute() && targetState.destination.isTopLevelRoute()) {
                        ExitTransition.None
                    } else {
                        fadeOut(animationSpec = tween(durationMillis = DETAIL_EXIT_MS))
                    }
                },
                popEnterTransition = {
                    if (initialState.destination.isTopLevelRoute() && targetState.destination.isTopLevelRoute()) {
                        EnterTransition.None
                    } else {
                        fadeIn(animationSpec = tween(durationMillis = DETAIL_ENTER_MS))
                    }
                },
                popExitTransition = {
                    if (initialState.destination.isTopLevelRoute() && targetState.destination.isTopLevelRoute()) {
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
                        onPlay = playFrom,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                        onOpenExploreTitle = { type, tmdbId ->
                            navController.navigate(ExploreTitleRoute(type, tmdbId))
                        },
                        onNavigateLibrary = { kind -> navigateTop(LibraryRoute(kind)) },
                        onNavigateExplore = { navigateTop(ExploreRoute) },
                        onNavigateDownloads = { navigateTop(DownloadsRoute) },
                    )
                }

                composable<LibraryRoute> { entry ->
                    val route = entry.toRoute<LibraryRoute>()
                    LibraryScreen(
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        dataStore = dataStore,
                        kind = route.kind,
                        onPlay = playFrom,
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
                    Box(Modifier.fillMaxSize().padding(top = Marquee.TopBarHeight + 4.dp)) {
                        DownloadsScreen(
                            signedIn = signedIn,
                            dataStore = dataStore,
                            onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                            onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
                        )
                    }
                }

                composable<AccountRoute> {
                    val sseConnected by sessionManager.sseConnected.collectAsState()
                    Box(Modifier.fillMaxSize().padding(top = Marquee.TopBarHeight + 4.dp)) {
                        AccountScreen(
                            sessionManager = sessionManager,
                            signedIn = signedIn,
                            sseConnected = sseConnected,
                            audioPassthrough = audioPassthrough,
                            onAudioPassthroughChange = onAudioPassthroughChange,
                        )
                    }
                }

                composable<MovieDetailRoute> { entry ->
                    val route = entry.toRoute<MovieDetailRoute>()
                    MovieDetailScreen(
                        movieId = route.movieId,
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        dataStore = dataStore,
                        onPlay = playFrom,
                        onOpenMovie = { navController.navigate(MovieDetailRoute(it)) },
                        onBack = { navController.popBackStack() },
                    )
                }

                composable<SeriesDetailRoute> { entry ->
                    val route = entry.toRoute<SeriesDetailRoute>()
                    // Read once each time the page comes back, so it is not reused later.
                    val lastPlayedEpisodeId = remember(entry) {
                        entry.savedStateHandle.remove<String>(LAST_PLAYED_EPISODE_KEY)
                    }
                    SeriesDetailScreen(
                        lastPlayedEpisodeId = lastPlayedEpisodeId,
                        seriesId = route.seriesId,
                        signedIn = signedIn,
                        sessionManager = sessionManager,
                        dataStore = dataStore,
                        onPlay = playFrom,
                        onOpenSeries = { navController.navigate(SeriesDetailRoute(it)) },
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
                        onPlay = playDefault,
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
                    DisposableEffect(Unit) { onDispose { dataStore.refreshAfterPlayback() } }
                    PlayerScreen(
                        target = PlaybackTarget.Movie(route.movieId),
                        signedIn = signedIn,
                        audioPassthrough = audioPassthrough,
                        initialStartSeconds = route.startSeconds.takeIf { it != PlayStart.ASK },
                        onPlayNextEpisode = { _, _ -> },
                        onClose = { navController.popBackStack() },
                    )
                }

                composable<PlayerEpisodeRoute> { entry ->
                    val route = entry.toRoute<PlayerEpisodeRoute>()
                    DisposableEffect(Unit) { onDispose { dataStore.refreshAfterPlayback() } }
                    PlayerScreen(
                        target = PlaybackTarget.Episode(route.seriesId, route.episodeId),
                        signedIn = signedIn,
                        audioPassthrough = audioPassthrough,
                        initialStartSeconds = route.startSeconds.takeIf { it != PlayStart.ASK },
                        onPlayNextEpisode = { seriesId, nextEpisodeId ->
                            navController.navigate(PlayerEpisodeRoute(seriesId, nextEpisodeId, 0.0)) {
                                popUpTo<PlayerEpisodeRoute> { inclusive = true }
                            }
                        },
                        onClose = {
                            // Up Next replaces this route, so it always names the episode on screen.
                            navController.previousBackStackEntry
                                ?.takeIf { it.destination.hasRoute<SeriesDetailRoute>() }
                                ?.savedStateHandle
                                ?.set(LAST_PLAYED_EPISODE_KEY, route.episodeId)
                            navController.popBackStack()
                        },
                    )
                }
            }
        }
        }

        if (showTopBar) {
            val libraryKind = if (currentDestination?.hasRoute<LibraryRoute>() == true) {
                backStackEntry?.toRoute<LibraryRoute>()?.kind
            } else {
                null
            }
            val selectedDestination = when {
                currentDestination?.hasRoute<SearchRoute>() == true -> TopDestination.Search
                libraryKind == "tv" -> TopDestination.Shows
                libraryKind != null -> TopDestination.Movies
                currentDestination?.hasRoute<ExploreRoute>() == true -> TopDestination.Discover
                currentDestination?.hasRoute<DownloadsRoute>() == true -> TopDestination.Downloads
                currentDestination?.hasRoute<AccountRoute>() == true -> null
                else -> TopDestination.Home
            }
            val accountSelected = currentDestination?.hasRoute<AccountRoute>() == true
            MarqueeTopBar(
                destinations = visibleDestinations,
                selectedDestination = selectedDestination,
                downloadsStateFlow = dataStore.downloads,
                accountSelected = accountSelected,
                accountName = signedIn.user?.name?.takeIf { it.isNotBlank() } ?: "Account",
                barFocusRequester = barFocusRequester,
                tabRequesters = tabRequesters,
                accountRequester = accountRequester,
                onTabFocused = { dest -> onTabFocused(dest.route) },
                onAccountFocused = { onTabFocused(AccountRoute) },
                onSelectDestination = { dest -> selectFromBar(dest.route) },
                onSelectAccount = { selectFromBar(AccountRoute) },
                onExitDown = { enterContentFromBar() },
                onMoveAlongBar = { shellFocus.viewerInBar = true },
                onBarFocusChanged = { hasFocus ->
                    shellFocus.barHasFocus = hasFocus
                    if (hasFocus && SystemClock.uptimeMillis() - focusTracker.upPressedAt < UP_INTO_BAR_MS) {
                        shellFocus.viewerInBar = true
                    }
                    if (!hasFocus) shellFocus.viewerInBar = false
                },
            )
        }
    }
}

@Composable
private fun MarqueeTopBar(
    destinations: List<TopDestination>,
    selectedDestination: TopDestination?,
    downloadsStateFlow: StateFlow<DownloadsCacheState>,
    accountSelected: Boolean,
    accountName: String,
    barFocusRequester: FocusRequester,
    tabRequesters: Map<TopDestination, FocusRequester>,
    accountRequester: FocusRequester,
    onTabFocused: (TopDestination) -> Unit,
    onAccountFocused: () -> Unit,
    onSelectDestination: (TopDestination) -> Unit,
    onSelectAccount: () -> Unit,
    onExitDown: () -> Unit,
    onMoveAlongBar: () -> Unit,
    onBarFocusChanged: (Boolean) -> Unit,
) {
    val downloadsState by downloadsStateFlow.collectAsState()
    val requesters = tabRequesters
    val fallback = when {
        accountSelected -> accountRequester
        selectedDestination != null -> requesters.getValue(selectedDestination)
        else -> FocusRequester.Default
    }
    val latestOnBarFocusChanged by rememberUpdatedState(onBarFocusChanged)
    DisposableEffect(Unit) {
        onDispose { latestOnBarFocusChanged(false) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Marquee.Edge, end = Marquee.Edge, top = Marquee.TopBarTop)
            .focusRequester(barFocusRequester)
            .onFocusChanged { onBarFocusChanged(it.hasFocus) }
            // Entering the bar always lands on the selected tab, never on whatever was focused last.
            .focusProperties {
                onEnter = {
                    if (fallback != FocusRequester.Default && fallback.requestFocus()) cancelFocusChange()
                }
            }
            // The screen under the bar is full-bleed, so it starts behind the bar and the platform's
            // focus search never finds it below. Down goes into the screen here instead.
            .onPreviewKeyEvent { event ->
                when (event.key) {
                    Key.DirectionDown -> {
                        if (event.type == KeyEventType.KeyDown) onExitDown()
                        true
                    }
                    Key.DirectionLeft, Key.DirectionRight -> {
                        if (event.type == KeyEventType.KeyDown) onMoveAlongBar()
                        false
                    }
                    else -> false
                }
            }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ConstellarrBrandMark(modifier = Modifier.padding(end = 11.dp).size(20.dp))
        destinations.filter { it != TopDestination.Search }.forEach { destination ->
            MarqueeTab(
                label = destination.label,
                selected = destination == selectedDestination,
                badge = destination == TopDestination.Downloads && downloadsState.activeDownloadCount > 0,
                onClick = { onSelectDestination(destination) },
                onFocused = { onTabFocused(destination) },
                modifier = Modifier.focusRequester(requesters.getValue(destination)),
            )
        }
        Spacer(Modifier.weight(1f))
        if (TopDestination.Search in destinations) {
            MarqueeTab(
                label = "",
                icon = Icons.Rounded.Search,
                contentDescription = "Search",
                selected = selectedDestination == TopDestination.Search,
                onClick = { onSelectDestination(TopDestination.Search) },
                onFocused = { onTabFocused(TopDestination.Search) },
                modifier = Modifier.focusRequester(requesters.getValue(TopDestination.Search)),
            )
        }
        AccountAvatarButton(
            name = accountName,
            selected = accountSelected,
            onClick = onSelectAccount,
            onFocused = onAccountFocused,
            modifier = Modifier.focusRequester(accountRequester),
        )
    }
}

@Composable
private fun AccountAvatarButton(
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier
            .padding(start = 4.dp)
            .size(28.dp)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            },
        shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.Accent,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Foreground,
            focusedContentColor = ConstellarrColors.Background,
        ),
        border = ClickableSurfaceDefaults.border(
            border = if (selected) {
                Border(BorderStroke(1.5.dp, ConstellarrColors.Foreground), shape = CircleShape)
            } else {
                Border.None
            },
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = avatarInitials(name),
                style = ConstellarrType.Caption.copy(
                    color = if (focused) ConstellarrColors.Background else ConstellarrColors.Foreground,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
        }
    }
}
