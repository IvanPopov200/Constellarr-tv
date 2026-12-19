package app.constellarr.tv.feature.player

import app.constellarr.tv.core.api.StreamTrack
import app.constellarr.tv.player.PlayerTrack
import app.constellarr.tv.player.PlayerTracks
import java.util.Locale
import kotlinx.serialization.Serializable

/*
 * Remembers the audio and subtitle tracks the viewer picks, and picks them again.
 *
 * - In a series, the last choice applies to every episode: the same language and the same kind of
 *   track (forced, SDH, commentary), since an episode's track numbers can differ from the last one.
 * - Elsewhere, the subtitle choice is remembered for the language being spoken: English subtitles
 *   for Japanese audio, none for English audio.
 * - Until the viewer picks, the player keeps the choice applied as tracks arrive, since libVLC adds
 *   external subtitles after the file's own tracks and may select one of them by itself.
 */

/** What the player knows about one track: its language and kind, from libVLC and Jellyfin. */
data class TrackTraits(
    val language: String?,
    val forced: Boolean,
    val hearingImpaired: Boolean,
    val commentary: Boolean,
    val label: String,
)

data class DescribedTrack(
    val track: PlayerTrack,
    val traits: TrackTraits,
)

data class DescribedTracks(
    val audio: List<DescribedTrack> = emptyList(),
    val subtitles: List<DescribedTrack> = emptyList(),
) {
    /** The tracks with readable names, for the player's menus. */
    val forDisplay: PlayerTracks
        get() = PlayerTracks(
            audio = audio.map { it.track.copy(label = it.traits.label) },
            subtitles = subtitles.map { it.track.copy(label = it.traits.label) },
        )

    val selectedAudio: DescribedTrack? get() = audio.firstOrNull { it.track.selected }
    val selectedSubtitle: DescribedTrack? get() = subtitles.firstOrNull { it.track.selected }
}

@Serializable
data class TrackChoice(
    val language: String? = null,
    val forced: Boolean = false,
    val hearingImpaired: Boolean = false,
    val commentary: Boolean = false,
    val label: String = "",
)

@Serializable
data class SubtitleChoice(
    val off: Boolean = false,
    val track: TrackChoice? = null,
)

@Serializable
data class SeriesTracks(
    val audio: TrackChoice? = null,
    val subtitle: SubtitleChoice? = null,
    val updatedAt: Long = 0L,
)

@Serializable
data class TrackMemory(
    val series: Map<String, SeriesTracks> = emptyMap(),
    /** Subtitle choice by the language of the audio that played when it was made. */
    val subtitlesByAudio: Map<String, SubtitleChoice> = emptyMap(),
)

/** What to change: a track id to select, or subtitles off. Null ids leave libVLC's choice. */
data class TrackSelection(
    val audioId: String? = null,
    val subtitleId: String? = null,
    val subtitlesOff: Boolean = false,
)

internal const val MAX_REMEMBERED_SERIES = 300

private val GENERIC_LABEL = Regex("""^track \d+( - \[[^\]]*])?$""", RegexOption.IGNORE_CASE)
private val FORCED_WORD = Regex("""\bforced\b""", RegexOption.IGNORE_CASE)
private val SDH_WORD = Regex("""\b(sdh|cc|hearing[ -]impaired|hoh)\b""", RegexOption.IGNORE_CASE)
private val COMMENTARY_WORD = Regex("""\bcommentary\b""", RegexOption.IGNORE_CASE)

private val UNDETERMINED = setOf("und", "unknown", "undetermined", "mis", "mul", "zxx", "qaa", "")

// ISO 639-2 bibliographic codes, which Java's Locale does not know; it uses the terminology ones.
private val BIBLIOGRAPHIC = mapOf(
    "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "chi" to "zh", "cze" to "cs",
    "dut" to "nl", "fre" to "fr", "geo" to "ka", "ger" to "de", "gre" to "el", "ice" to "is",
    "mac" to "mk", "mao" to "mi", "may" to "ms", "per" to "fa", "rum" to "ro", "slo" to "sk",
    "tib" to "bo", "wel" to "cy", "scc" to "sr", "scr" to "hr",
)

private val LANGUAGE_INDEX: Map<String, String> by lazy {
    buildMap {
        for (code in Locale.getISOLanguages()) {
            val locale = Locale.Builder().setLanguage(code).build()
            put(code, code)
            runCatching { locale.isO3Language }.getOrNull()?.takeIf { it.isNotBlank() }?.let { put(it, code) }
            locale.getDisplayLanguage(Locale.ENGLISH).lowercase(Locale.ROOT).takeIf { it.isNotBlank() && it != code }
                ?.let { putIfAbsent(it, code) }
        }
        BIBLIOGRAPHIC.forEach { (bib, code) -> if (containsKey(code)) put(bib, code) }
    }
}

/**
 * One form for a language however it is written: Jellyfin sends "eng" or "fre", libVLC "English",
 * some files "en-US". Unknown and undetermined languages are null.
 */
fun canonicalLanguage(raw: String?): String? {
    val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
    if (cleaned in UNDETERMINED) return null
    LANGUAGE_INDEX[cleaned]?.let { return it }
    // "en-US", "pt_BR"; "Spanish; Castilian", "Greek, Modern (1453-)".
    val primary = cleaned.split('-', '_').first()
    LANGUAGE_INDEX[primary]?.let { return it }
    val name = cleaned.split(',', ';', '(').first().trim()
    return LANGUAGE_INDEX[name]
}

private fun normalizedLabel(label: String): String =
    label.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), " ").trim()

/**
 * Lines libVLC's tracks up with Jellyfin's, which come in the same order: the file's own tracks,
 * then external subtitles. Jellyfin's details are used only when the counts match and no language
 * disagrees, so a file libVLC reads differently never gets the wrong labels.
 */
fun describeTracks(tracks: PlayerTracks, audioStreams: List<StreamTrack>, subtitleStreams: List<StreamTrack>): DescribedTracks =
    DescribedTracks(
        audio = describe(tracks.audio, audioStreams),
        subtitles = describe(tracks.subtitles, subtitleStreams),
    )

private fun describe(tracks: List<PlayerTrack>, streams: List<StreamTrack>): List<DescribedTrack> {
    val aligned = streams.size == tracks.size && tracks.indices.all { i ->
        val ours = canonicalLanguage(tracks[i].language)
        val theirs = canonicalLanguage(streams[i].language)
        ours == null || theirs == null || ours == theirs
    }
    return tracks.mapIndexed { i, track ->
        val stream = if (aligned) streams[i] else null
        val words = listOfNotNull(track.label, stream?.title, stream?.displayTitle).joinToString(" ")
        val label = if (stream != null && GENERIC_LABEL.matches(track.label.trim())) {
            stream.displayTitle?.takeIf { it.isNotBlank() } ?: stream.title?.takeIf { it.isNotBlank() } ?: track.label
        } else {
            track.label
        }
        DescribedTrack(
            track = track,
            traits = TrackTraits(
                language = canonicalLanguage(track.language) ?: canonicalLanguage(stream?.language),
                forced = stream?.forced == true || FORCED_WORD.containsMatchIn(words),
                hearingImpaired = stream?.hearingImpaired == true || SDH_WORD.containsMatchIn(words),
                commentary = COMMENTARY_WORD.containsMatchIn(words),
                label = label,
            ),
        )
    }
}

fun TrackTraits.toChoice(): TrackChoice = TrackChoice(
    language = language,
    forced = forced,
    hearingImpaired = hearingImpaired,
    commentary = commentary,
    label = label,
)

/** The track that best answers a remembered choice: same language first, then the same kind. */
fun bestMatch(candidates: List<DescribedTrack>, choice: TrackChoice): DescribedTrack? {
    val pool = if (choice.language != null) {
        candidates.filter { it.traits.language == choice.language }
    } else {
        val wanted = normalizedLabel(choice.label)
        candidates.filter { wanted.isNotEmpty() && normalizedLabel(it.traits.label) == wanted }
    }
    return pool.maxByOrNull { candidate ->
        val t = candidate.traits
        (if (t.forced == choice.forced) 4 else 0) +
            (if (t.commentary == choice.commentary) 3 else 0) +
            (if (t.hearingImpaired == choice.hearingImpaired) 2 else 0) +
            (if (normalizedLabel(t.label) == normalizedLabel(choice.label)) 1 else 0)
    }
}

/**
 * The tracks to select for what the viewer chose before. Subtitles follow the series' choice, or
 * else the choice last made for the language the audio will be in.
 */
fun chooseTracks(tracks: DescribedTracks, memory: TrackMemory, seriesId: String?): TrackSelection {
    val series = seriesId?.let { memory.series[it] }
    val audio = series?.audio?.let { bestMatch(tracks.audio, it) }
    val audioLanguage = (audio ?: tracks.selectedAudio)?.traits?.language
    val subtitleChoice = series?.subtitle ?: audioLanguage?.let { memory.subtitlesByAudio[it] }
    val current = tracks.selectedSubtitle
    return when {
        subtitleChoice == null -> TrackSelection(audioId = audio?.track?.id)
        subtitleChoice.off -> TrackSelection(
            audioId = audio?.track?.id,
            // A forced track carries the lines in another language that everyone needs; keep it.
            subtitlesOff = current != null && !current.traits.forced,
        )
        else -> TrackSelection(
            audioId = audio?.track?.id,
            subtitleId = subtitleChoice.track?.let { bestMatch(tracks.subtitles, it) }?.track?.id,
        )
    }
}

fun TrackMemory.withAudioChoice(seriesId: String?, choice: TrackChoice, now: Long): TrackMemory {
    if (seriesId == null) return this
    val entry = (series[seriesId] ?: SeriesTracks()).copy(audio = choice, updatedAt = now)
    return copy(series = trimmed(series + (seriesId to entry)))
}

fun TrackMemory.withSubtitleChoice(seriesId: String?, choice: SubtitleChoice, audioLanguage: String?, now: Long): TrackMemory {
    var next = this
    if (seriesId != null) {
        val entry = (series[seriesId] ?: SeriesTracks()).copy(subtitle = choice, updatedAt = now)
        next = next.copy(series = trimmed(series + (seriesId to entry)))
    }
    if (audioLanguage != null) {
        next = next.copy(subtitlesByAudio = next.subtitlesByAudio + (audioLanguage to choice))
    }
    return next
}

private fun trimmed(series: Map<String, SeriesTracks>): Map<String, SeriesTracks> =
    if (series.size <= MAX_REMEMBERED_SERIES) {
        series
    } else {
        series.entries
            .sortedByDescending { it.value.updatedAt }
            .take(MAX_REMEMBERED_SERIES)
            .associate { it.key to it.value }
    }
