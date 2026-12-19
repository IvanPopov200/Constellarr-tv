package app.constellarr.tv.feature.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.TitlePerson
import app.constellarr.tv.core.api.TitleTrailer
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.ui.HeroArt
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueeBackdrop
import app.constellarr.tv.core.ui.MarqueeFactCard
import app.constellarr.tv.core.ui.MarqueePersonCard
import app.constellarr.tv.core.ui.MarqueeRow
import app.constellarr.tv.core.ui.ProvideTvVerticalBringIntoViewSpec
import app.constellarr.tv.core.ui.resolveArtwork

private val YOUTUBE_KEY = Regex("[a-zA-Z0-9_-]{11}")

/** The first usable YouTube trailer key, or null. */
fun trailerKey(trailers: List<TitleTrailer>): String? =
    trailers.firstOrNull { it.key.matches(YOUTUBE_KEY) && it.type.equals("Trailer", ignoreCase = true) }?.key
        ?: trailers.firstOrNull { it.key.matches(YOUTUBE_KEY) }?.key

/** Opens a trailer in the YouTube app (or browser). Back returns here. */
@Composable
fun rememberTrailerOpener(onUnavailable: (String) -> Unit): (String) -> Unit {
    val handler = LocalUriHandler.current
    return remember(handler) {
        { key ->
            try {
                handler.openUri("https://www.youtube.com/watch?v=$key")
            } catch (_: IllegalArgumentException) {
                onUnavailable("No app on this TV can play YouTube trailers.")
            }
        }
    }
}

/**
 * A Marquee title page: the ambient backdrop stays put; the hero block and the shelves under it
 * scroll together. Focus on the hero buttons always brings the page back to the top.
 */
@Composable
fun TitlePageLayout(
    art: HeroArt?,
    heroHeight: Dp,
    hero: @Composable () -> Unit,
    shelves: LazyListScope.() -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        MarqueeBackdrop(art = art)
        val listState = rememberLazyListState()
        val pinned = remember { setOf<Any>("title-hero") }
        ProvideTvVerticalBringIntoViewSpec(listState = listState, pinnedTopKeys = pinned) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 40.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "title-hero", contentType = "hero") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(heroHeight),
                    ) { hero() }
                }
                item(key = "title-shelves-top", contentType = "fade") {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp),
                    )
                }
                shelves()
            }
        }
    }
}

/** Shelves sit on a dark band so they stay readable once they scroll over the backdrop. */
fun Modifier.shelfBackground(): Modifier = background(
    Brush.verticalGradient(
        0f to ConstellarrColors.Background.copy(alpha = 0.55f),
        0.35f to ConstellarrColors.Background.copy(alpha = 0.92f),
        1f to ConstellarrColors.Background,
    ),
)

fun LazyListScope.castShelf(
    people: List<TitlePerson>,
    serverUrl: String,
    token: String,
) {
    if (people.isEmpty()) return
    item(key = "shelf-cast", contentType = "cast") {
        MarqueeRow(title = "Cast", gap = 12.dp, modifier = Modifier.shelfBackground()) {
            items(people.take(16), key = { "${it.id}-${it.role}-${it.name}" }, contentType = { "person" }) { person ->
                MarqueePersonCard(
                    name = person.name,
                    role = person.role,
                    photo = resolveArtwork(serverUrl, token, person.photo, 180),
                )
            }
        }
    }
}

fun LazyListScope.factsShelf(facts: List<Pair<String, String>>) {
    val visible = facts.filter { it.second.isNotBlank() }
    if (visible.isEmpty()) return
    item(key = "shelf-facts", contentType = "facts") {
        Column(modifier = Modifier.fillMaxWidth().shelfBackground()) {
            MarqueeRow(title = "Details", gap = 12.dp) {
                items(visible, key = { it.first }, contentType = { "fact" }) { (label, value) ->
                    MarqueeFactCard(label = label, value = value)
                }
            }
        }
    }
}

/** Remembers which hero button had focus, so Back from the player lands on it again. */
class HeroFocusMemory {
    var lastButton by mutableStateOf<String?>(null)
}

@Composable
fun rememberHeroFocusMemory(): HeroFocusMemory = remember { HeroFocusMemory() }

val TitleButtonGap = Arrangement.spacedBy(8.dp)
val TitleHeroPadding = PaddingValues(start = Marquee.Edge)
