package app.constellarr.tv.player

import android.media.MediaCodecList
import android.os.Build
import android.view.Display

internal data class ScreenMode(val width: Int, val height: Int, val hz: Float)

internal data class TvCapabilities(
    val currentMode: ScreenMode?,
    val highestMode: ScreenMode?,
    val hdrFormats: List<String>?,
    val hardwareVideo: List<String>?,
    val audioDecoders: List<String>?,
)

internal fun highestMode(modes: List<ScreenMode>): ScreenMode? =
    modes.maxWithOrNull(compareBy<ScreenMode> { it.width.toLong() * it.height }.thenBy { it.hz })

private fun Display.Mode.screenMode() = ScreenMode(physicalWidth, physicalHeight, refreshRate)

internal fun hdrFormats(types: List<Int>): List<String> = types.map { type ->
    when (type) {
        Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
        Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
        Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
        Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
        else -> "Other HDR"
    }
}.distinct()

private val videoFormats = mapOf(
    "video/avc" to "H.264",
    "video/hevc" to "HEVC",
    "video/x-vnd.on2.vp9" to "VP9",
    "video/av01" to "AV1",
    "video/dolby-vision" to "Dolby Vision",
)

private val audioFormats = mapOf(
    "audio/mp4a-latm" to "AAC",
    "audio/ac3" to "AC-3",
    "audio/eac3" to "E-AC-3",
    "audio/eac3-joc" to "E-AC-3 JOC",
    "audio/vnd.dts" to "DTS",
    "audio/vnd.dts.hd" to "DTS-HD",
    "audio/true-hd" to "TrueHD",
)

// A display mode, decoder and connected receiver can all have different capabilities.
// Report only what Android advertises. Querying the codec list can block on vendor services.
@Suppress("DEPRECATION")
internal fun readTvCapabilities(display: Display?): TvCapabilities {
    val modes = runCatching { display?.supportedModes?.toList() }.getOrNull()
    val hdr = runCatching {
        if (Build.VERSION.SDK_INT >= 34) {
            modes?.flatMap { it.supportedHdrTypes.toList() }
        } else {
            display?.hdrCapabilities?.supportedHdrTypes?.toList()
        }
    }.getOrNull()
    val decoders = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filterNot { it.isEncoder }
    }.getOrNull()
    fun listedFormats(formats: Map<String, String>, hardwareOnly: Boolean) = runCatching {
        val types = decoders?.filter { !hardwareOnly || it.isHardware() }
            ?.flatMap { it.supportedTypes.toList() }
            ?.map { it.lowercase() }
        types?.let { formats.filterKeys(it::contains).values.toList() }
    }.getOrNull()
    return TvCapabilities(
        currentMode = runCatching { display?.mode?.screenMode() }.getOrNull(),
        highestMode = modes?.let { highestMode(it.map { mode -> mode.screenMode() }) },
        hdrFormats = hdr?.let(::hdrFormats),
        hardwareVideo = listedFormats(videoFormats, hardwareOnly = true),
        audioDecoders = listedFormats(audioFormats, hardwareOnly = false),
    )
}
