package app.constellarr.tv.player

import org.junit.Assert.assertEquals
import org.junit.Test

class VlcTrackMappingTest {

    @Test
    fun dropsTheDisableEntryAndMarksTheSelectedTrack() {
        val tracks = mapVlcTracks(
            tracks = listOf(-1 to "Disable", 1 to "English [DTS-HD MA 5.1] - [English]", 3 to "Commentary - [French]"),
            selectedId = 3,
        )

        assertEquals(listOf("1", "3"), tracks.map { it.id })
        assertEquals(listOf(false, true), tracks.map { it.selected })
        assertEquals(listOf("English", "French"), tracks.map { it.language })
        assertEquals("English [DTS-HD MA 5.1] - [English]", tracks[0].label)
    }

    @Test
    fun namesUnnamedTracksByPositionAndLeavesTheirLanguageEmpty() {
        val tracks = mapVlcTracks(tracks = listOf(-1 to "Disable", 4 to null, 5 to "  "), selectedId = -1)

        assertEquals(listOf("Track 1", "Track 2"), tracks.map { it.label })
        assertEquals(listOf("", ""), tracks.map { it.language })
        assertEquals(listOf(false, false), tracks.map { it.selected })
    }
}
