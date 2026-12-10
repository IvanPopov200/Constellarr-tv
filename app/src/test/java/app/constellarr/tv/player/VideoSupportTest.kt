package app.constellarr.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoSupportTest {
    private val noDecoder: (String, Int, Int) -> Boolean = { _, _, _ -> false }
    private val anyDecoder: (String, Int, Int) -> Boolean = { _, _, _ -> true }

    @Test
    fun dolbyVisionWithoutAFallbackLayerIsAProblemOnEveryDevice() {
        assertEquals(VideoProblem.DolbyVisionOnly, videoProblem("hevc", 3840, 2160, true, anyDecoder))
    }

    @Test
    fun largeVideoWithoutAHardwareDecoderIsAProblem() {
        assertEquals(VideoProblem.NoHardwareDecoder, videoProblem("av1", 3840, 2160, false, noDecoder))
        assertEquals(VideoProblem.NoHardwareDecoder, videoProblem("VC1", 1920, 1080, false, noDecoder))
    }

    @Test
    fun theDeviceIsAskedForTheAndroidMediaTypeAndSize() {
        val asked = mutableListOf<Triple<String, Int, Int>>()
        val problem = videoProblem("hevc", 3832, 1600, false) { mediaType, width, height ->
            asked += Triple(mediaType, width, height)
            true
        }
        assertNull(problem)
        assertEquals(listOf(Triple("video/hevc", 3832, 1600)), asked)
    }

    @Test
    fun smallVideoIsLeftToSoftwareDecoding() {
        assertNull(videoProblem("av1", 1280, 720, false, noDecoder))
        assertNull(videoProblem("mpeg4", 720, 576, false, noDecoder))
    }

    @Test
    fun unknownCodecOrSizeMakesNoClaim() {
        assertNull(videoProblem("theora", 1920, 1080, false, noDecoder))
        assertNull(videoProblem("hevc", 0, 0, false, noDecoder))
    }
}
