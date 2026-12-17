package app.constellarr.tv.feature.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.Pick
import app.constellarr.tv.core.session.SessionDataStore
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val WATCH_TONIGHT_MOODS = listOf("Surprise me", "Quick (under 100m)", "Gripping", "Comfort", "Mind-bending", "Comedy")

@Composable
internal fun WatchTonight(
    signedIn: SessionState.SignedIn,
    dataStore: SessionDataStore,
    openMovie: (String) -> Unit,
    openSeries: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val api = signedIn.api
    val available by dataStore.watchTonightAvailable.collectAsState()
    var mood by remember(api) { mutableStateOf("") }
    var loading by remember(api) { mutableStateOf(false) }
    var picks by remember(api) { mutableStateOf(emptyList<Pick>()) }
    var message by remember(api) { mutableStateOf("") }
    LaunchedEffect(dataStore) {
        dataStore.ensureWatchTonightChecked()
    }
    if (available != true) return
    val padding = PaddingValues(horizontal = ConstellarrSpace.OverscanHorizontal)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Watch tonight", style = ConstellarrType.Heading, modifier = Modifier.padding(padding))
        LazyRow(contentPadding = padding, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(WATCH_TONIGHT_MOODS, key = { it }, contentType = { "chip" }) { label ->
                TvFilterChip(label, label == mood, onClick = {
                    if (!loading) {
                        loading = true
                        picks = emptyList()
                        mood = label
                        message = "Picking from your library…"
                        scope.launch {
                            try {
                                picks = DiscoveryApi.watchTonight(api, label, if (label.startsWith("Quick")) 100 else 0)
                                message = if (picks.isEmpty()) "No matches. Try another mood." else picks.first().reason
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                message = "Could not load suggestions. Choose a mood to try again."
                            } finally {
                                loading = false
                            }
                        }
                    }
                })
            }
        }
        if (message.isNotBlank()) Text(message, modifier = Modifier.padding(padding), maxLines = 2)
        if (picks.isNotEmpty()) LazyRow(contentPadding = padding, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(picks, key = { "${it.mediaType}:${it.libraryId}:${it.title}" }, contentType = { "poster-card" }) { pick ->
                val movie = pick.mediaType == "movie"
                TvPosterCard(
                    title = pick.title, subtitle = pick.year?.toString(),
                    kind = if (movie) MediaKind.Movie else MediaKind.Tv,
                    rating = pick.rating.takeIf { it > 0 },
                    artwork = resolveArtwork(signedIn.connection.serverUrl, signedIn.connection.token, pick.poster, 320),
                    onFocused = { message = pick.reason },
                    onClick = { if (movie) openMovie(pick.libraryId) else openSeries(pick.libraryId) },
                )
            }
        }
    }
}
