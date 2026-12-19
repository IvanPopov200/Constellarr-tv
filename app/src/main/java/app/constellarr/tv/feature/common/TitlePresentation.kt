package app.constellarr.tv.feature.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.JellyfinHomeItem
import app.constellarr.tv.core.api.JellyfinWatch
import app.constellarr.tv.core.api.MediaFile
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.TitleView
import app.constellarr.tv.core.session.TitleArtCache
import app.constellarr.tv.core.session.rememberTitleArt
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.ui.ArtworkRequest
import app.constellarr.tv.core.ui.HeroArt
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.MarqueeHeroInfo
import app.constellarr.tv.core.ui.MarqueeProgressLine
import app.constellarr.tv.core.ui.formatDuration
import app.constellarr.tv.core.ui.heroBackdropSrc
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.feature.library.bestFile
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.delay

/** One line of context under the hero meta line. */
@Immutable
sealed interface HeroContext {
    data class Progress(val fraction: Float, val label: String) : HeroContext
    data class Line(val text: String, val watched: Boolean = false) : HeroContext
    data class Why(val lead: String, val text: String) : HeroContext
}

/** Everything the ambient hero shows for the focused title. */
@Immutable
data class HeroSubject(
    val key: String,
    val title: String,
    val mediaType: String,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val meta: List<String> = emptyList(),
    val rating: Double? = null,
    val chips: List<String> = emptyList(),
    val synopsis: String? = null,
    val context: HeroContext? = null,
)

private val UHD = Regex("""2160p|\b4k\b|\buhd\b""", RegexOption.IGNORE_CASE)
private val FHD = Regex("""1080p""", RegexOption.IGNORE_CASE)
private val HD720 = Regex("""720p""", RegexOption.IGNORE_CASE)
private val DOLBY_VISION = Regex("""\bDV\b|dolby[ ._-]?vision|\bDoVi\b""", RegexOption.IGNORE_CASE)
private val HDR10_PLUS = Regex("""HDR10\+|HDR10Plus""", RegexOption.IGNORE_CASE)
private val HDR = Regex("""\bHDR(10)?\b""", RegexOption.IGNORE_CASE)
private val ATMOS = Regex("""atmos""", RegexOption.IGNORE_CASE)
private val DTS_HD = Regex("""DTS[ ._-]?HD|DTS[ ._-]?X""", RegexOption.IGNORE_CASE)
private val TRUEHD = Regex("""TrueHD""", RegexOption.IGNORE_CASE)
private val DDP = Regex("""\bDDP|DD\+|\bEAC3\b|\bE-AC-3\b""", RegexOption.IGNORE_CASE)
private val HEVC = Regex("""x265|h\.?265|\bhevc\b""", RegexOption.IGNORE_CASE)
private val AVC = Regex("""x264|h\.?264|\bavc\b""", RegexOption.IGNORE_CASE)
private val AV1 = Regex("""\bav1\b""", RegexOption.IGNORE_CASE)
private val TEN_BIT = Regex("""10[ ._-]?bit""", RegexOption.IGNORE_CASE)
private val AAC = Regex("""\bAAC""", RegexOption.IGNORE_CASE)
private val CHANNELS = Regex("""(?<![0-9])([2578])[ .]1(?![0-9])""")

/** Picture and sound badges read from the file name and quality ("4K", "Dolby Vision", "Dolby Atmos"). */
fun specChips(fileName: String?, quality: String? = null): List<String> {
    val text = listOfNotNull(fileName, quality).joinToString(" ")
    if (text.isBlank()) return emptyList()
    val chips = mutableListOf<String>()
    when {
        UHD.containsMatchIn(text) -> chips += "4K"
        FHD.containsMatchIn(text) -> chips += "HD"
    }
    when {
        DOLBY_VISION.containsMatchIn(text) -> chips += "Dolby Vision"
        HDR10_PLUS.containsMatchIn(text) -> chips += "HDR10+"
        HDR.containsMatchIn(text) -> chips += "HDR"
    }
    when {
        ATMOS.containsMatchIn(text) -> chips += "Dolby Atmos"
        DTS_HD.containsMatchIn(text) -> chips += "DTS-HD"
        TRUEHD.containsMatchIn(text) -> chips += "TrueHD"
        DDP.containsMatchIn(text) -> chips += "Dolby Digital+"
    }
    return chips
}

/** The Details row facts for a file: video and audio lines when the name carries them. */
fun videoFact(fileName: String?): String {
    val text = fileName.orEmpty()
    val resolution = when {
        UHD.containsMatchIn(text) -> "3840 × 2160"
        FHD.containsMatchIn(text) -> "1920 × 1080"
        HD720.containsMatchIn(text) -> "1280 × 720"
        else -> null
    }
    val codec = when {
        HEVC.containsMatchIn(text) -> "HEVC"
        AV1.containsMatchIn(text) -> "AV1"
        AVC.containsMatchIn(text) -> "H.264"
        else -> null
    }
    val depth = if (TEN_BIT.containsMatchIn(text)) "10-bit" else null
    val range = when {
        DOLBY_VISION.containsMatchIn(text) -> "Dolby Vision"
        HDR10_PLUS.containsMatchIn(text) -> "HDR10+"
        HDR.containsMatchIn(text) -> "HDR10"
        else -> null
    }
    return listOfNotNull(resolution, codec, depth, range).joinToString(" · ")
}

fun audioFact(fileName: String?): String {
    val text = fileName.orEmpty()
    return listOfNotNull(
        if (ATMOS.containsMatchIn(text)) "Dolby Atmos" else null,
        if (TRUEHD.containsMatchIn(text)) "TrueHD" else null,
        if (DTS_HD.containsMatchIn(text)) "DTS-HD" else null,
        if (!TRUEHD.containsMatchIn(text) && DDP.containsMatchIn(text)) "Dolby Digital+" else null,
        if (AAC.containsMatchIn(text)) "AAC" else null,
        CHANNELS.find(text)?.value?.replace(' ', '.'),
    ).joinToString(" ")
}

fun mediaFileName(file: MediaFile?): String? =
    file?.path?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() }

/** "ends 10:42 PM" for a title with [remainingSeconds] left, in the TV's own time format. */
fun endsAtText(remainingSeconds: Double, now: LocalTime = LocalTime.now(), locale: Locale = Locale.getDefault()): String {
    val end = now.plusSeconds(remainingSeconds.coerceAtLeast(0.0).toLong())
    return "ends ${end.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))}"
}

fun remainingLabel(remainingSeconds: Double): String =
    "${formatDuration(remainingSeconds)} left · ${endsAtText(remainingSeconds)}"

private fun genreText(genres: List<String>): String? =
    genres.filter { it.isNotBlank() }.take(2).joinToString(", ").takeIf { it.isNotBlank() }

fun movieMeta(movie: Movie): List<String> = listOfNotNull(
    movie.metadata.year.takeIf { it > 0 }?.toString(),
    movie.metadata.runtime.takeIf { it > 0 }?.let { formatDuration(it * 60.0) },
    movie.metadata.certification.takeIf { it.isNotBlank() },
    genreText(movie.metadata.genres),
)

fun seriesMeta(series: Series): List<String> {
    val seasons = series.metadata.totalSeasons?.takeIf { it > 0 }
        ?: series.episodes.map { it.season }.filter { it > 0 }.distinct().size.takeIf { it > 0 }
    return listOfNotNull(
        series.metadata.year.takeIf { it > 0 }?.toString(),
        seasons?.let { "$it season${if (it == 1) "" else "s"}" } ?: "Series",
        series.metadata.certification.takeIf { it.isNotBlank() },
        genreText(series.metadata.genres),
    )
}

fun watchContext(watch: JellyfinWatch?): HeroContext? {
    if (watch == null || !watch.inProgress || watch.runtimeSeconds <= 0.0) return null
    val remaining = (watch.runtimeSeconds - watch.positionSeconds).coerceAtLeast(0.0)
    return HeroContext.Progress(
        fraction = (watch.positionSeconds / watch.runtimeSeconds).toFloat(),
        label = remainingLabel(remaining),
    )
}

fun movieSubject(movie: Movie, watch: JellyfinWatch? = null, context: HeroContext? = watchContext(watch)): HeroSubject {
    val file = bestFile(movie.files)
    return HeroSubject(
        key = "movie:${movie.id}",
        title = movie.metadata.title.ifBlank { "Untitled" },
        mediaType = "movie",
        imdbId = movie.metadata.imdbId.takeIf { it.isNotBlank() },
        poster = movie.metadata.poster,
        meta = movieMeta(movie),
        rating = movie.metadata.rating?.takeIf { it > 0.0 },
        chips = specChips(mediaFileName(file), file?.quality),
        synopsis = movie.metadata.plot.takeIf { it.isNotBlank() },
        context = context,
    )
}

fun seriesSubject(series: Series, context: HeroContext? = null, synopsis: String? = null): HeroSubject = HeroSubject(
    key = "tv:${series.id}",
    title = series.metadata.title.ifBlank { "Untitled" },
    mediaType = "tv",
    imdbId = series.metadata.imdbId.takeIf { it.isNotBlank() },
    poster = series.metadata.poster,
    meta = seriesMeta(series),
    rating = series.metadata.rating?.takeIf { it > 0.0 },
    synopsis = synopsis ?: series.metadata.plot.takeIf { it.isNotBlank() },
    context = context,
)

fun exploreSubject(card: ExploreCard, why: String? = null): HeroSubject {
    val inLibrary = !card.libraryId.isNullOrBlank()
    val context = when {
        why != null -> HeroContext.Why("Picked for you.", why)
        card.libraryStatus == "available" -> null
        !inLibrary && card.requestStatus != null -> HeroContext.Line("Requested · ${card.requestStatus.replace('-', ' ')}")
        !inLibrary -> HeroContext.Why("Not in your library yet.", "OK opens it, and you can request it there.")
        else -> null
    }
    return HeroSubject(
        key = "explore:${card.mediaType}:${card.tmdbId}",
        title = card.title.ifBlank { "Untitled" },
        mediaType = card.mediaType,
        imdbId = card.imdbId,
        tmdbId = card.tmdbId.takeIf { it > 0 },
        poster = card.poster,
        backdrop = card.backdrop,
        meta = listOfNotNull(
            card.year?.takeIf { it > 0 }?.toString(),
            if (card.mediaType == "movie") "Movie" else "Series",
            genreText(card.genres),
        ),
        rating = card.rating.takeIf { it > 0.0 },
        synopsis = card.overview.takeIf { it.isNotBlank() },
        context = context,
    )
}

/** Continue watching and Next up items, enriched with the library title when there is one. */
fun jellyfinSubject(item: JellyfinHomeItem, movie: Movie?, series: Series?, nextUp: Boolean): HeroSubject {
    val base = when {
        movie != null -> movieSubject(movie, context = null)
        series != null -> seriesSubject(series)
        else -> HeroSubject(
            key = "jf:${item.id}",
            title = item.title.ifBlank { "Untitled" },
            mediaType = if (item.mediaType == "movie") "movie" else "tv",
            poster = item.image,
            meta = listOfNotNull(item.year?.takeIf { it > 0 }?.toString()),
        )
    }
    val episodeLine = if (item.mediaType != "movie" && item.season != null && item.episode != null) {
        buildString {
            append("S${item.season} · E${item.episode}")
            item.episodeTitle?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        }
    } else {
        null
    }
    val fraction = item.progress?.takeIf { it.isFinite() && it > 0.0 }?.let { (it / 100.0).toFloat() }
    val minutesLeft = item.minutesLeft?.takeIf { it > 0 }
    val context = when {
        nextUp && episodeLine != null -> HeroContext.Line("Next episode · $episodeLine")
        fraction != null && minutesLeft != null -> HeroContext.Progress(
            fraction = fraction,
            label = listOfNotNull(episodeLine, remainingLabel(minutesLeft * 60.0)).joinToString(" · "),
        )
        episodeLine != null -> HeroContext.Line(episodeLine)
        else -> null
    }
    return base.copy(key = "jf:${item.id}", context = context)
}

/** Cards and hero use different TMDB sizes of the same backdrop. */
fun cardBackdropSrc(src: String?): String? {
    val trimmed = src?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return trimmed.replace(Regex("/(w1280|original)/"), "/w780/")
}

@Immutable
data class HeroPresentation(
    val subject: HeroSubject?,
    val view: TitleView?,
    val art: HeroArt?,
    val logo: ArtworkRequest?,
)

/**
 * Resolves the hero for the focused title. Text follows focus at once; the backdrop and logo wait
 * until focus settles, so a fast scroll through a row does not load every backdrop it passes.
 */
@Composable
fun rememberHeroPresentation(
    client: ApiClient,
    serverUrl: String,
    token: String,
    subject: HeroSubject?,
    settleMs: Long = 280L,
): HeroPresentation {
    val subjectKey = subject?.let { TitleArtCache.key(client, it.mediaType, it.imdbId, it.tmdbId) }
    val settled by produceState(initialValue = subject, subject) {
        if (TitleArtCache.peek(subjectKey) == null) delay(settleMs)
        value = subject
    }
    val loaded by rememberTitleArt(client, settled?.mediaType, settled?.imdbId, settled?.tmdbId)
    val settledView = loaded?.takeIf { settled?.key == subject?.key }
    val view = TitleArtCache.peek(subjectKey) ?: settledView
    val backdropSubject = settled
    val backdropView = backdropSubject?.let { s ->
        TitleArtCache.peek(TitleArtCache.key(client, s.mediaType, s.imdbId, s.tmdbId)) ?: loaded
    }
    val art = backdropSubject?.let { s ->
        val backdrop = backdropView?.backdrop?.takeIf { it.isNotBlank() } ?: s.backdrop
        HeroArt(
            backdrop = resolveArtwork(serverUrl, token, heroBackdropSrc(backdrop), 1280),
            poster = resolveArtwork(serverUrl, token, s.poster ?: backdropView?.card?.poster, 400),
        )
    }
    val logo = view?.logo?.takeIf { it.isNotBlank() }?.let { resolveArtwork(serverUrl, token, it, 560) }
    return HeroPresentation(subject = subject, view = view, art = art, logo = logo)
}

/** The hero copy for a [HeroPresentation]: logo or title, meta line, context, synopsis. */
@Composable
fun HeroInfo(
    presentation: HeroPresentation,
    modifier: Modifier = Modifier,
    synopsisLines: Int = 3,
    logoMaxHeight: androidx.compose.ui.unit.Dp = 90.dp,
    actions: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? = null,
) {
    val subject = presentation.subject ?: return
    val heroContext = subject.context
    MarqueeHeroInfo(
        title = subject.title,
        logo = presentation.logo,
        meta = subject.meta,
        rating = subject.rating,
        chips = subject.chips,
        synopsis = subject.synopsis ?: presentation.view?.card?.overview?.takeIf { it.isNotBlank() },
        synopsisLines = synopsisLines,
        logoMaxHeight = logoMaxHeight,
        context = if (heroContext != null) ({ HeroContextLine(heroContext) }) else null,
        actions = actions,
        modifier = modifier,
    )
}

@Composable
fun HeroContextLine(context: HeroContext) {
    when (context) {
        is HeroContext.Progress -> MarqueeProgressLine(fraction = context.fraction, label = context.label)
        is HeroContext.Line -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                if (context.watched) Icons.Rounded.Check else Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = ConstellarrColors.Foreground,
                modifier = Modifier.size(13.dp),
            )
            Text(context.text, style = Marquee.ContextText, maxLines = 1)
        }
        is HeroContext.Why -> Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = ConstellarrColors.Foreground, fontWeight = FontWeight.SemiBold)) {
                    append(context.lead)
                }
                append(" ")
                append(context.text)
            },
            style = Marquee.ContextText.copy(fontWeight = FontWeight.Medium, color = Marquee.Meta),
            maxLines = 2,
        )
    }
}

fun titleCaseStatus(value: String): String =
    value.replace('-', ' ').replace('_', ' ').replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
