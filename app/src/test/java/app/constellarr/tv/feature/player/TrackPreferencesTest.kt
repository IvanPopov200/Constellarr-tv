package app.constellarr.tv.feature.player

import app.constellarr.tv.core.api.ApiJson
import app.constellarr.tv.core.api.StreamTrack
import app.constellarr.tv.player.PlayerTrack
import app.constellarr.tv.player.PlayerTracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPreferencesTest {
    private fun track(id: Int, label: String, language: String = "", selected: Boolean = false) =
        PlayerTrack(id = id.toString(), label = label, language = language, selected = selected)

    private fun stream(language: String?, display: String, forced: Boolean = false, sdh: Boolean = false, external: Boolean = false) =
        StreamTrack(language = language, title = null, displayTitle = display, forced = forced, hearingImpaired = sdh, external = external)

    // An episode as libVLC sees it: two audio tracks, three subtitles in the file, one external SRT.
    private fun episode(audioSelected: Int = 1, subtitleSelected: Int? = null): DescribedTracks {
        val tracks = PlayerTracks(
            audio = listOf(
                track(1, "Track 1 - [English]", "English", selected = audioSelected == 1),
                track(2, "Japanese - [Japanese]", "Japanese", selected = audioSelected == 2),
            ),
            subtitles = listOf(
                track(3, "English - [English]", "English", selected = subtitleSelected == 3),
                track(4, "SDH - [English]", "English", selected = subtitleSelected == 4),
                track(5, "Forced - [English]", "English", selected = subtitleSelected == 5),
                track(6, "Track 4", selected = subtitleSelected == 6),
            ),
        )
        return describeTracks(
            tracks,
            audioStreams = listOf(stream("eng", "English - AAC - Stereo"), stream("jpn", "Japanese - AAC - Stereo")),
            subtitleStreams = listOf(
                stream("eng", "English - SUBRIP"),
                stream("eng", "English - SDH - SUBRIP", sdh = true),
                stream("eng", "English - Forced - SUBRIP", forced = true),
                stream("fre", "French - SUBRIP - External", external = true),
            ),
        )
    }

    @Test
    fun languagesHaveOneFormHoweverWritten() {
        assertEquals("en", canonicalLanguage("eng"))
        assertEquals("en", canonicalLanguage("English"))
        assertEquals("en", canonicalLanguage("en-US"))
        assertEquals("fr", canonicalLanguage("fre"))
        assertEquals("fr", canonicalLanguage("fra"))
        assertEquals("fr", canonicalLanguage("French"))
        assertEquals("de", canonicalLanguage("ger"))
        assertEquals("ja", canonicalLanguage("jpn"))
        assertEquals("es", canonicalLanguage("Spanish; Castilian"))
        assertNull(canonicalLanguage("und"))
        assertNull(canonicalLanguage(""))
        assertNull(canonicalLanguage(null))
    }

    @Test
    fun jellyfinNamesAndKindsFillInWhatLibVlcLacks() {
        val described = episode()
        val external = described.subtitles.last()
        assertEquals("fr", external.traits.language)
        assertEquals("French - SUBRIP - External", external.traits.label)
        assertTrue(described.subtitles[1].traits.hearingImpaired)
        assertTrue(described.subtitles[2].traits.forced)
        // libVLC's own name stays when it says something.
        assertEquals("SDH - [English]", described.subtitles[1].traits.label)
        assertEquals("English - AAC - Stereo", described.audio[0].traits.label)
    }

    @Test
    fun jellyfinDetailsAreIgnoredWhenTheTracksDoNotLineUp() {
        val tracks = PlayerTracks(subtitles = listOf(track(3, "Track 1 - [German]", "German"), track(4, "Track 2")))
        val described = describeTracks(
            tracks,
            audioStreams = emptyList(),
            subtitleStreams = listOf(stream("eng", "English - SUBRIP"), stream("fre", "French - SUBRIP")),
        )
        assertEquals("de", described.subtitles[0].traits.language)
        assertNull(described.subtitles[1].traits.language)
        assertEquals("Track 2", described.subtitles[1].traits.label)
    }

    @Test
    fun aSeriesGetsTheSameKindOfSubtitleOnEveryEpisode() {
        val pickedOnEpisodeOne = episode(subtitleSelected = 4).subtitles[1]
        val memory = TrackMemory().withSubtitleChoice("series-1", SubtitleChoice(track = pickedOnEpisodeOne.traits.toChoice()), "en", 1L)

        // The next episode has its tracks in another order.
        val next = describeTracks(
            PlayerTracks(
                audio = listOf(track(1, "English - [English]", "English", selected = true)),
                subtitles = listOf(
                    track(7, "SDH - [English]", "English"),
                    track(8, "English - [English]", "English"),
                ),
            ),
            emptyList(),
            emptyList(),
        )
        assertEquals("7", chooseTracks(next, memory, "series-1").subtitleId)
    }

    @Test
    fun aSeriesKeepsItsAudioLanguage() {
        val japanese = episode(audioSelected = 2).audio[1]
        val memory = TrackMemory().withAudioChoice("series-1", japanese.traits.toChoice(), 1L)
        assertEquals("2", chooseTracks(episode(audioSelected = 1), memory, "series-1").audioId)
        // Films and other series are left alone.
        assertNull(chooseTracks(episode(audioSelected = 1), memory, "series-2").audioId)
        assertNull(chooseTracks(episode(audioSelected = 1), memory, null).audioId)
    }

    @Test
    fun subtitlesOffTurnsThemOffButKeepsForcedOnes() {
        val memory = TrackMemory().withSubtitleChoice("series-1", SubtitleChoice(off = true), "en", 1L)
        assertTrue(chooseTracks(episode(subtitleSelected = 3), memory, "series-1").subtitlesOff)
        assertFalse(chooseTracks(episode(subtitleSelected = 5), memory, "series-1").subtitlesOff)
        assertFalse(chooseTracks(episode(subtitleSelected = null), memory, "series-1").subtitlesOff)
    }

    @Test
    fun elsewhereSubtitlesFollowTheLanguageBeingSpoken() {
        val english = episode().subtitles[0].traits.toChoice()
        val memory = TrackMemory()
            .withSubtitleChoice(null, SubtitleChoice(track = english), "ja", 1L)
            .withSubtitleChoice(null, SubtitleChoice(off = true), "en", 2L)
        // A film nothing was remembered for.
        assertEquals("3", chooseTracks(episode(audioSelected = 2), memory, null).subtitleId)
        assertTrue(chooseTracks(episode(audioSelected = 1, subtitleSelected = 6), memory, null).subtitlesOff)
    }

    @Test
    fun aSeriesChoiceComesBeforeTheLanguageRule() {
        val sdh = episode().subtitles[1].traits.toChoice()
        val memory = TrackMemory()
            .withSubtitleChoice(null, SubtitleChoice(off = true), "en", 1L)
            .withSubtitleChoice("series-1", SubtitleChoice(track = sdh), null, 2L)
        assertEquals("4", chooseTracks(episode(), memory, "series-1").subtitleId)
    }

    @Test
    fun aRememberedLanguageThatIsMissingChangesNothing() {
        val german = TrackChoice(language = "de", label = "German")
        val memory = TrackMemory()
            .withAudioChoice("series-1", german, 1L)
            .withSubtitleChoice("series-1", SubtitleChoice(track = german), "de", 1L)
        assertEquals(TrackSelection(), chooseTracks(episode(), memory, "series-1"))
    }

    @Test
    fun nothingRememberedChangesNothing() {
        assertEquals(TrackSelection(), chooseTracks(episode(subtitleSelected = 6), TrackMemory(), "series-1"))
    }

    @Test
    fun commentaryIsOnlyChosenWhenItWasChosenBefore() {
        val tracks = describeTracks(
            PlayerTracks(
                audio = listOf(
                    track(1, "Commentary - [English]", "English"),
                    track(2, "English - [English]", "English", selected = true),
                ),
            ),
            emptyList(),
            emptyList(),
        )
        assertEquals("2", bestMatch(tracks.audio, TrackChoice(language = "en", label = "Main"))?.track?.id)
        assertEquals("1", bestMatch(tracks.audio, TrackChoice(language = "en", commentary = true, label = "Commentary"))?.track?.id)
    }

    @Test
    fun memoryKeepsTheMostRecentSeries() {
        var memory = TrackMemory()
        for (i in 0..MAX_REMEMBERED_SERIES) {
            memory = memory.withAudioChoice("s$i", TrackChoice(language = "en"), i.toLong())
        }
        assertEquals(MAX_REMEMBERED_SERIES, memory.series.size)
        assertFalse("s0" in memory.series)
        assertTrue("s$MAX_REMEMBERED_SERIES" in memory.series)
    }

    @Test
    fun memorySurvivesARoundTrip() {
        val memory = TrackMemory()
            .withAudioChoice("series-1", TrackChoice(language = "ja", label = "Japanese"), 5L)
            .withSubtitleChoice("series-1", SubtitleChoice(off = true), "ja", 6L)
        val json = ApiJson.encodeToString(TrackMemory.serializer(), memory)
        assertEquals(memory, ApiJson.decodeFromString(TrackMemory.serializer(), json))
    }
}
