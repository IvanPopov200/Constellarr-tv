package app.constellarr.tv.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.Pick
import app.constellarr.tv.core.session.SessionDataStore
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueePill
import app.constellarr.tv.core.ui.MarqueePosterCard
import app.constellarr.tv.core.ui.MarqueeRowHeader
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.TvFocusLazyRow
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.feature.common.HeroContext
import app.constellarr.tv.feature.common.HeroSubject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val WATCH_TONIGHT_MOODS = listOf("Surprise me", "Quick (under 100m)", "Gripping", "Comfort", "Mind-bending", "Comedy")

/** Mood picks from the viewer's own library. Shown only when the server has recommendations enabled. */
@Composable
internal fun WatchTonight(
    signedIn: SessionState.SignedIn,
    dataStore: SessionDataStore,
    openMovie: (String) -> Unit,
    openSeries: (String) -> Unit,
    onFocusSubject: (HeroSubject) -> Unit = {},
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
    val padding = PaddingValues(start = Marquee.Edge, end = Marquee.Edge, top = 8.dp, bottom = 12.dp)
    Column(modifier = Modifier.fillMaxWidth().padding(top = 11.dp)) {
        MarqueeRowHeader(title = "Watch tonight", modifier = Modifier.padding(bottom = 3.dp))
        TvFocusLazyRow(
            contentPadding = padding,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(WATCH_TONIGHT_MOODS, key = { it }, contentType = { "mood" }) { label ->
                MarqueePill(
                    label = label,
                    icon = if (label == mood) Icons.Rounded.Check else null,
                    onClick = {
                        if (!loading) {
                            loading = true
                            picks = emptyList()
                            mood = label
                            message = "Picking from your library…"
                            scope.launch {
                                try {
                                    picks = DiscoveryApi.watchTonight(api, label, if (label.startsWith("Quick")) 100 else 0)
                                    message = if (picks.isEmpty()) "No matches. Try another mood." else ""
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    message = "Could not load suggestions. Choose a mood to try again."
                                } finally {
                                    loading = false
                                }
                            }
                        }
                    },
                )
            }
        }
        if (message.isNotBlank()) {
            Text(
                message,
                style = Marquee.MetaText,
                modifier = Modifier.padding(horizontal = Marquee.Edge),
                maxLines = 2,
            )
        }
        if (picks.isNotEmpty()) {
            key(mood) {
                TvFocusLazyRow(
                    contentPadding = PaddingValues(start = Marquee.Edge, end = Marquee.Edge, top = 8.dp, bottom = 15.dp),
                    horizontalArrangement = Arrangement.spacedBy(Marquee.CardGap),
                ) {
                    items(picks, key = { "${it.mediaType}:${it.libraryId}:${it.title}" }, contentType = { "poster" }) { pick ->
                        val movie = pick.mediaType == "movie"
                        MarqueePosterCard(
                            title = pick.title,
                            kind = if (movie) MediaKind.Movie else MediaKind.Tv,
                            poster = resolveArtwork(signedIn.connection.serverUrl, signedIn.connection.token, pick.poster, 240),
                            onFocused = {
                                onFocusSubject(
                                    HeroSubject(
                                        key = "pick:${pick.mediaType}:${pick.libraryId}",
                                        title = pick.title,
                                        mediaType = pick.mediaType,
                                        tmdbId = pick.tmdbId,
                                        poster = pick.poster,
                                        backdrop = pick.backdrop,
                                        meta = listOfNotNull(pick.year?.toString(), pick.genres.take(2).joinToString(", ").ifBlank { null }),
                                        rating = pick.rating.takeIf { it > 0 },
                                        context = pick.reason.takeIf { it.isNotBlank() }?.let { HeroContext.Why("Why tonight.", it) },
                                    ),
                                )
                            },
                            onClick = { if (movie) openMovie(pick.libraryId) else openSeries(pick.libraryId) },
                        )
                    }
                }
            }
        }
    }
}
