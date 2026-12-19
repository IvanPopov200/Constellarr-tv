package app.constellarr.tv.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build

// Why a file's video would not play properly here, as far as can be told before playing it.
enum class VideoProblem {
    // libVLC falls back to decoding on the CPU, which a TV cannot keep up with at this size.
    NoHardwareDecoder,

    // libVLC decodes the picture without the Dolby Vision colour data, which leaves it green and purple.
    DolbyVisionOnly,
}

// A TV's CPU decodes up to 720p in software without dropping frames.
private const val SOFTWARE_DECODE_MAX_PIXELS = 1280L * 720L

// Jellyfin's codec names and the Android media types libVLC asks the platform to decode them as.
private val ANDROID_MEDIA_TYPES = mapOf(
    "h264" to "video/avc",
    "hevc" to "video/hevc",
    "av1" to "video/av01",
    "vp9" to "video/x-vnd.on2.vp9",
    "vp8" to "video/x-vnd.on2.vp8",
    "mpeg2video" to "video/mpeg2",
    "mpeg4" to "video/mp4v-es",
    "vc1" to "video/wvc1",
    "wmv3" to "video/x-ms-wmv",
)

fun videoProblemOnThisDevice(codec: String, width: Int, height: Int, dolbyVisionOnly: Boolean): VideoProblem? =
    videoProblem(codec, width, height, dolbyVisionOnly, ::deviceHasHardwareDecoder)

// Takes the device check as a parameter so the rules stay testable without Android's codec list.
internal fun videoProblem(
    codec: String,
    width: Int,
    height: Int,
    dolbyVisionOnly: Boolean,
    hasHardwareDecoder: (mediaType: String, width: Int, height: Int) -> Boolean,
): VideoProblem? {
    if (dolbyVisionOnly) return VideoProblem.DolbyVisionOnly
    // An unknown codec or size is no evidence either way; the stall notice covers a file that then fails.
    val mediaType = ANDROID_MEDIA_TYPES[codec.lowercase()] ?: return null
    if (width <= 0 || height <= 0) return null
    if (width.toLong() * height <= SOFTWARE_DECODE_MAX_PIXELS) return null
    return if (hasHardwareDecoder(mediaType, width, height)) null else VideoProblem.NoHardwareDecoder
}

private fun deviceHasHardwareDecoder(mediaType: String, width: Int, height: Int): Boolean =
    try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            !info.isEncoder &&
                info.isHardware() &&
                info.supportedTypes.any { it.equals(mediaType, ignoreCase = true) } &&
                info.fits(mediaType, width, height)
        }
    } catch (_: RuntimeException) {
        // A codec list that cannot be read is no reason to keep the original file from playing.
        true
    }

internal fun MediaCodecInfo.isHardware(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        isHardwareAccelerated
    } else {
        !name.startsWith("OMX.google.", ignoreCase = true) && !name.startsWith("c2.android.", ignoreCase = true)
    }

// Compares against the largest size only: decoders also list alignment rules that real files break and still play.
private fun MediaCodecInfo.fits(mediaType: String, width: Int, height: Int): Boolean {
    val video = getCapabilitiesForType(mediaType).videoCapabilities ?: return false
    val maxWidth = video.supportedWidths.upper
    val maxHeight = video.supportedHeights.upper
    return (width <= maxWidth && height <= maxHeight) || (height <= maxWidth && width <= maxHeight)
}
