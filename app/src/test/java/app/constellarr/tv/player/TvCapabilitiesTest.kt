package app.constellarr.tv.player

import android.view.Display.HdrCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvCapabilitiesTest {
    @Test
    fun topModeNeverCombinesTheLargestSizeWithAnUnrelatedRefreshRate() {
        val modes = listOf(ScreenMode(1920, 1080, 120f), ScreenMode(3840, 2160, 60f), ScreenMode(3840, 2160, 30f))
        assertEquals(ScreenMode(3840, 2160, 60f), highestMode(modes))
        assertNull(highestMode(emptyList()))
    }

    @Test
    fun reportedFormatsDoNotAssumeHdr10PlusOrDuplicateModes() {
        val formats = listOf(HdrCapabilities.HDR_TYPE_HDR10, HdrCapabilities.HDR_TYPE_DOLBY_VISION)
        assertEquals(listOf("HDR10", "Dolby Vision"), hdrFormats(formats + formats))
        assertEquals(listOf("HLG", "HDR10+"), hdrFormats(listOf(HdrCapabilities.HDR_TYPE_HLG, HdrCapabilities.HDR_TYPE_HDR10_PLUS)))
        assertEquals(emptyList<String>(), hdrFormats(emptyList()))
    }
}
