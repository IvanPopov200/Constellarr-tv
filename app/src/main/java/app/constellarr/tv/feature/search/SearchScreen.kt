package app.constellarr.tv.feature.search

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.session.SessionDataStore
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.ui.LocalShellFocus
import app.constellarr.tv.core.ui.ShellContentEntry
import app.constellarr.tv.core.ui.awaitContentTurn
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueeActionSheet
import app.constellarr.tv.core.ui.MarqueePill
import app.constellarr.tv.core.ui.MarqueePosterCard
import app.constellarr.tv.core.ui.MarqueeToastHost
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.OnScreenKeyboard
import app.constellarr.tv.core.ui.SheetAction
import app.constellarr.tv.core.ui.TvFocusLazyRow
import app.constellarr.tv.core.ui.rememberMarqueeToast
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.feature.explore.ExploreRequestSheet
import app.constellarr.tv.feature.explore.canRequest
import app.constellarr.tv.feature.explore.cardMediaKind
import app.constellarr.tv.feature.explore.exploreCardStatus
import app.constellarr.tv.feature.explore.openExploreCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import app.constellarr.tv.core.api.SearchTitle
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import androidx.compose.runtime.rememberCoroutineScope

/** Discover results minus titles already shown from the library, so each title appears once. */
internal fun outsideLibrary(
    cards: List<ExploreCard>,
    libraryIds: Set<String>,
    libraryImdbIds: Set<String> = emptySet(),
): List<ExploreCard> =
    cards
        .filter { card -> card.libraryId.isNullOrBlank() || card.libraryId !in libraryIds }
        .filter { card -> card.imdbId.isNullOrBlank() || card.imdbId.lowercase() !in libraryImdbIds }
        .filter { it.libraryStatus != "available" || it.libraryId.isNullOrBlank() }
        .distinctBy { if (it.tmdbId > 0) "${it.mediaType}:${it.tmdbId}" else "${it.mediaType}:${it.imdbId}:${it.title}" }

/** A server title-search hit as a Discover card; it has no TMDB id until it is opened. */
internal fun SearchTitle.toCard(mediaType: String): ExploreCard = ExploreCard(
    mediaType = mediaType,
    imdbId = imdbId,
    title = title,
    year = year.takeIf { it > 0 },
    overview = plot,
    poster = poster,
    rating = rating ?: 0.0,
)

private sealed interface SearchSheet {
    data class Card(val card: ExploreCard) : SearchSheet
    data class Request(val card: ExploreCard) : SearchSheet
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    signedIn: SessionState.SignedIn,
    dataStore: SessionDataStore,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
) {
    val permissions = signedIn.user?.permissions.orEmpty()
    val canLibraryRead = Permissions.LIBRARY_READ in permissions
    val canDiscover = canLibraryRead || Permissions.REQUESTS_WRITE in permissions || Permissions.REQUESTS_READ in permissions

    var query by rememberSaveable { mutableStateOf("") }
    var settled by remember { mutableStateOf(query.trim()) }
    var discover by remember { mutableStateOf<List<ExploreCard>>(emptyList()) }
    var discoverLoading by remember { mutableStateOf(false) }
    var discoverError by remember { mutableStateOf<String?>(null) }
    var discoverTick by remember { mutableIntStateOf(0) }
    var sheet by remember { mutableStateOf<SearchSheet?>(null) }
    var recents by remember { mutableStateOf(RecentSearches.all()) }
    val toast = rememberMarqueeToast()
    val scope = rememberCoroutineScope()
    val firstKey = remember { FocusRequester() }

    val library by dataStore.library.collectAsState()
    val explore by dataStore.explore.collectAsState()
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    val voiceIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Search movies and shows")
        }
    }
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { query = it }
        }
    }

    LaunchedEffect(dataStore, canLibraryRead) {
        if (canLibraryRead) dataStore.ensureLibraryLoaded()
        if (canDiscover) dataStore.ensureExploreLoaded()
    }

    // Coming back from a result lands on that results row (the row remembers the poster);
    // otherwise typing starts on the first key.
    var lastRow by rememberSaveable { mutableStateOf<String?>(null) }
    val libraryRowFocus = remember { FocusRequester() }
    val outsideRowFocus = remember { FocusRequester() }
    val shellFocus = LocalShellFocus.current
    ShellContentEntry(firstKey)
    LaunchedEffect(Unit) {
        val back = lastRow
        // Opened from the tab bar: focus stays there until the viewer comes down.
        if (back == null) shellFocus.awaitContentTurn()
        repeat(20) {
            withFrameNanos { }
            val target = when (back) {
                "library" -> libraryRowFocus
                "outside" -> outsideRowFocus
                else -> firstKey
            }
            val ok = try {
                target.requestFocus()
            } catch (_: IllegalStateException) {
                false
            }
            if (ok) {
                lastRow = null
                return@LaunchedEffect
            }
        }
        lastRow = null
    }

    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            settled = ""
            return@LaunchedEffect
        }
        delay(400L)
        settled = trimmed
    }

    LaunchedEffect(signedIn.connection, settled, canDiscover, discoverTick) {
        if (!canDiscover || settled.length < 2) {
            discover = emptyList()
            discoverLoading = false
            discoverError = null
            return@LaunchedEffect
        }
        discoverLoading = true
        discoverError = null
        try {
            discover = try {
                DiscoveryApi.search(signedIn.api, settled)
            } catch (e: ApiError) {
                if (e.status != 503) throw e
                // Without TMDB search, fall back to the server's own title search; titles resolve when opened.
                coroutineScope {
                    val movies = async { DiscoveryApi.searchTitles(signedIn.api, "movie", settled) }
                    val shows = async { DiscoveryApi.searchTitles(signedIn.api, "tv", settled) }
                    (movies.await().map { it.toCard("movie") } + shows.await().map { it.toCard("tv") })
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            discover = emptyList()
            discoverError = if (e.status == 503) null else e.message.ifBlank { "Search failed." }
        } catch (e: Throwable) {
            discover = emptyList()
            discoverError = e.message?.takeIf { it.isNotBlank() } ?: "Search failed."
        } finally {
            discoverLoading = false
        }
    }

    val active = query.trim()
    val libraryHits = remember(library.movies, library.series, active, canLibraryRead) {
        if (!canLibraryRead || active.isEmpty()) emptyList() else rankLibrarySearch(library.movies, library.series, active)
    }
    val libraryIds = remember(libraryHits) { libraryHits.map { it.id }.toSet() }
    val libraryImdbIds = remember(libraryHits, library.movies, library.series) {
        val ids = libraryHits.map { it.id }.toSet()
        (library.movies.filter { it.id in ids }.map { it.metadata.imdbId } + library.series.filter { it.id in ids }.map { it.metadata.imdbId })
            .filter { it.isNotBlank() }
            .map { it.lowercase() }
            .toSet()
    }
    val outside = remember(discover, libraryIds, libraryImdbIds) { outsideLibrary(discover, libraryIds, libraryImdbIds) }
    val trending = remember(explore.response) {
        explore.response?.rows?.firstOrNull { it.id == "trending-week" }?.cards.orEmpty().take(12)
    }

    fun openCard(card: ExploreCard) {
        if (card.tmdbId > 0) {
            openExploreCard(signedIn, card, onOpenMovie, onOpenSeries, onOpenExploreTitle)
            return
        }
        val imdb = card.imdbId?.takeIf { it.isNotBlank() } ?: return
        scope.launch {
            try {
                val view = DiscoveryApi.getTitleByImdb(signedIn.api, card.mediaType, imdb)
                openExploreCard(signedIn, view.card.copy(tmdbId = view.tmdbId.takeIf { it > 0 } ?: view.card.tmdbId), onOpenMovie, onOpenSeries, onOpenExploreTitle)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toast.show("Could not open ${card.title}. ${e.message.orEmpty()}".trim())
            }
        }
    }

    fun saveRecent(q: String) {
        RecentSearches.remember(q)
        recents = RecentSearches.all()
    }

    Box(modifier = Modifier.fillMaxSize().background(ConstellarrColors.Background)) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = Marquee.HeroTop),
        ) {
            Column(
                modifier = Modifier
                    .padding(start = Marquee.Edge)
                    .width(280.dp)
                    .fillMaxHeight()
                    .focusRestorer(firstKey)
                    .focusGroup(),
            ) {
                QueryBox(query)
                OnScreenKeyboard(
                    onText = { query = (query + it).take(80) },
                    onDelete = { query = query.dropLast(1) },
                    onClear = { query = "" },
                    firstKeyFocus = firstKey,
                    onVoice = {
                        try {
                            voiceLauncher.launch(voiceIntent)
                        } catch (_: ActivityNotFoundException) {
                            toast.show("Voice search is not available on this TV.")
                        }
                    },
                    modifier = Modifier.padding(top = 11.dp),
                )
                if (recents.isNotEmpty()) {
                    Text(
                        "Recent searches",
                        style = Marquee.SubCaption.copy(fontSize = 11.5.sp, color = Marquee.Faint, fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(top = 15.dp, bottom = 7.dp),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        recents.take(5).forEach { recent ->
                            MarqueePill(label = recent, icon = Icons.Rounded.History, onClick = { query = recent })
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .padding(start = 40.dp)
                    .fillMaxSize()
                    .focusGroup(),
                contentPadding = PaddingValues(bottom = 40.dp),
            ) {
                when {
                    active.isEmpty() -> {
                        item(key = "hint") {
                            Text(
                                "Type a title with the letters on the left. Results from your library come first.",
                                style = Marquee.MetaText.copy(color = Marquee.Muted),
                                modifier = Modifier.padding(end = Marquee.Edge, bottom = 6.dp),
                            )
                        }
                        if (trending.isNotEmpty()) {
                            item(key = "trending") {
                                SearchRow(title = "Trending this week") {
                                    items(trending, key = { "t:${it.mediaType}:${it.tmdbId}" }) { card ->
                                        ExplorePoster(card, serverUrl, token, onMenu = { sheet = SearchSheet.Card(card) }) {
                                            openCard(card)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        if (libraryHits.isNotEmpty()) {
                            item(key = "library") {
                                SearchRow(title = "In your library", focusRequester = libraryRowFocus) {
                                    items(libraryHits, key = { "l:${it.kind}:${it.id}" }) { hit ->
                                        MarqueePosterCard(
                                            title = hit.title,
                                            poster = resolveArtwork(serverUrl, token, hit.poster, 240),
                                            kind = hit.kind,
                                            showCaption = true,
                                            subtitle = hit.year.takeIf { it > 0 }?.toString(),
                                            progress = hit.progress?.div(100f),
                                            onClick = {
                                                saveRecent(active)
                                                lastRow = "library"
                                                if (hit.kind == MediaKind.Movie) onOpenMovie(hit.id) else onOpenSeries(hit.id)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        if (outside.isNotEmpty()) {
                            item(key = "outside") {
                                SearchRow(
                                    title = if (libraryHits.isEmpty()) "Not in your library · request" else "Not in your library",
                                    focusRequester = outsideRowFocus,
                                ) {
                                    items(outside, key = { "d:${it.mediaType}:${it.tmdbId}:${it.imdbId}:${it.title}" }) { card ->
                                        ExplorePoster(card, serverUrl, token, caption = true, onMenu = { sheet = SearchSheet.Card(card) }) {
                                            saveRecent(active)
                                            lastRow = "outside"
                                            openCard(card)
                                        }
                                    }
                                }
                            }
                        }
                        val waiting = discoverLoading || active != settled
                        if (libraryHits.isEmpty() && outside.isEmpty()) {
                            item(key = "none") {
                                Text(
                                    when {
                                        waiting && canDiscover -> "Searching for “$active”…"
                                        discoverError != null -> "Discover search failed: $discoverError"
                                        else -> "Nothing called “$active” in your library${if (canDiscover) " or in Discover" else ""}. Try fewer letters."
                                    },
                                    style = Marquee.MetaText.copy(color = Marquee.Muted),
                                    modifier = Modifier.padding(end = Marquee.Edge),
                                )
                            }
                        } else if (discoverError != null) {
                            item(key = "discover-error") {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Discover search failed.", style = Marquee.MetaText.copy(color = Marquee.Muted))
                                    MarqueePill(label = "Try again", onClick = { discoverTick++ })
                                }
                            }
                        }
                    }
                }
            }
        }
        MarqueeToastHost(toast)
    }

    when (val current = sheet) {
        null -> Unit
        is SearchSheet.Card -> {
            val card = current.card
            MarqueeActionSheet(
                title = card.title,
                subtitle = exploreCardStatus(card)?.label,
                actions = buildList {
                    add(
                        SheetAction(
                            "Go to details",
                            { openCard(card) },
                            icon = Icons.AutoMirrored.Rounded.Article,
                        ),
                    )
                    if (card.tmdbId > 0 && card.canRequest(signedIn)) add(SheetAction("Request", { sheet = SearchSheet.Request(card) }, icon = Icons.Rounded.Add))
                },
                onDismiss = { if (sheet === current) sheet = null },
            )
        }

        is SearchSheet.Request -> ExploreRequestSheet(
            signedIn = signedIn,
            card = current.card,
            onRequested = {
                sheet = null
                toast.show("Requested ${current.card.title}. It shows up in your library when it is ready.")
                discoverTick++
            },
            onDismiss = { sheet = null },
        )
    }
}

@Composable
private fun QueryBox(query: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(ConstellarrColors.Card)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = Marquee.Muted, modifier = Modifier.size(17.dp))
        if (query.isEmpty()) {
            Text("Movies and shows", style = Marquee.ContextText.copy(fontSize = 16.sp, color = Color636366, fontWeight = FontWeight.Medium), maxLines = 1)
        } else {
            Text(query, style = Marquee.ContextText.copy(fontSize = 17.sp), maxLines = 1, modifier = Modifier.weight(1f, fill = false))
        }
        Box(
            Modifier
                .width(1.5.dp)
                .height(20.dp)
                .background(ConstellarrColors.Signal),
        )
    }
}

private val Color636366 = androidx.compose.ui.graphics.Color(0xFF636366)

@Composable
private fun SearchRow(
    title: String,
    focusRequester: FocusRequester? = null,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Text(title, style = Marquee.RowTitle, maxLines = 1)
        TvFocusLazyRow(
            contentPadding = PaddingValues(start = 0.dp, end = Marquee.Edge, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
            content = content,
        )
    }
}

@Composable
private fun ExplorePoster(
    card: ExploreCard,
    serverUrl: String,
    token: String,
    caption: Boolean = true,
    onMenu: () -> Unit,
    onClick: () -> Unit,
) {
    val inLibrary = card.libraryStatus == "available"
    MarqueePosterCard(
        title = card.title,
        poster = resolveArtwork(serverUrl, token, card.poster, 240),
        kind = cardMediaKind(card.mediaType),
        subtitle = listOfNotNull(card.year?.takeIf { it > 0 }?.toString(), exploreCardStatus(card)?.label).joinToString(" · "),
        badge = if (inLibrary) "In library" else null,
        showCaption = caption,
        onMenu = onMenu,
        onClick = onClick,
    )
}
