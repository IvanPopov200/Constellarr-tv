package app.constellarr.tv.feature.player

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.constellarr.tv.core.api.OriginalVideo
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.player.PlaybackEngineHandle
import app.constellarr.tv.player.PlaybackStats
import app.constellarr.tv.player.ScreenMode
import app.constellarr.tv.player.TvCapabilities
import app.constellarr.tv.player.readTvCapabilities
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val UNKNOWN = "Not reported"

// libVLC 3 uses the compatible layer on hybrid Dolby Vision files. Android does not
// tell this player whether the panel subsequently engaged that HDR picture mode.
internal fun baseLayer(type: String?): String? = when (type?.lowercase()) {
    "doviwithhdr10" -> "HDR10"
    "doviwithhdr10plus" -> "HDR10+"
    "doviwithhlg" -> "HLG"
    "doviwithsdr" -> "SDR"
    else -> null
}

internal fun rangeLabel(type: String?): String? = when (type?.lowercase()) {
    "sdr" -> "SDR"
    "hdr" -> "HDR"
    "hdr10" -> "HDR10"
    "hdr10plus" -> "HDR10+"
    "hlg" -> "HLG"
    "dovi" -> "Dolby Vision"
    else -> baseLayer(type)?.let { "Dolby Vision + $it" }
}

private fun codecName(raw: String?): String? {
    val codec = raw?.trim()?.lowercase() ?: return null
    return when {
        "hevc" in codec || "h.265" in codec -> "HEVC"
        "h264" in codec || "h.264" in codec -> "H.264"
        "av1" in codec -> "AV1"
        "vp9" in codec -> "VP9"
        "aac" in codec -> "AAC"
        "e-ac3" in codec || "eac3" in codec -> "E-AC-3"
        "ac3" in codec || "a/52" in codec -> "AC-3"
        "truehd" in codec -> "TrueHD"
        "dts" in codec -> "DTS"
        else -> raw.takeIf { it.isNotBlank() && "://" !in it }?.take(24)
    }
}

private fun decimal(value: Double) = String.format(Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')

private fun resolution(width: Int?, height: Int?) =
    if (width != null && width > 0 && height != null && height > 0) "${width}×$height" else null

private fun details(vararg values: String?) = values.filterNotNull().joinToString(" · ").ifEmpty { UNKNOWN }

private fun videoFormat(codec: String?, width: Int?, height: Int?, fps: Double?) = details(
    codecName(codec),
    resolution(width, height),
    fps?.takeIf { it.isFinite() && it > 0 }?.let { "${decimal(it)} fps" },
)

// Only a direct play can borrow missing details from the original file.
internal fun streamFormat(stats: PlaybackStats?, original: OriginalVideo?, converted: Boolean): String {
    val fallback = original.takeUnless { converted }
    val hasSize = resolution(stats?.width, stats?.height) != null
    return videoFormat(
        stats?.videoCodec?.takeIf { it.isNotBlank() } ?: fallback?.codec,
        if (hasSize) stats?.width else fallback?.width,
        if (hasSize) stats?.height else fallback?.height,
        stats?.frameRate?.takeIf { it > 0 && it.isFinite() } ?: fallback?.frameRate,
    )
}

internal fun receiveMbps(previous: Long?, current: Long?, elapsedMs: Long): Double? {
    if (previous == null || current == null || current < previous || elapsedMs <= 0L) return null
    return (current - previous) * 0.008 / elapsedMs
}

private fun ScreenMode?.label() = this?.let {
    details(resolution(width, height), hz.takeIf { it > 0 && it.isFinite() }?.let { "${decimal(it.toDouble())} Hz" })
} ?: UNKNOWN

private fun List<String>?.formats() = this?.joinToString(" · ")?.ifBlank { "None listed" } ?: UNKNOWN

@Composable
internal fun PlaybackInfo(
    original: OriginalVideo?,
    engine: PlaybackEngineHandle?,
    qualityBitrate: Long?,
    conversionReason: String?,
    passthrough: Boolean,
    paused: Boolean,
    waiting: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    var device by remember { mutableStateOf<TvCapabilities?>(null) }
    var stats by remember(engine) { mutableStateOf<PlaybackStats?>(null) }
    var rate by remember(engine) { mutableStateOf<Double?>(null) }
    LaunchedEffect(lifecycle, view, engine) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val display = view.display
            launch { device = withContext(Dispatchers.IO) { readTvCapabilities(display) } }
            var lastBytes: Long? = null
            var lastTime = 0L
            while (true) {
                val sample = runCatching { engine?.stats() }.getOrNull()
                val now = SystemClock.elapsedRealtime()
                stats = sample
                rate = receiveMbps(lastBytes, sample?.receivedBytes, now - lastTime)
                lastBytes = sample?.receivedBytes
                lastTime = now
                delay(1_000)
            }
        }
    }

    val shape = RoundedCornerShape(ConstellarrRadius.Lg)
    val sample = stats
    Column(
        modifier = modifier
            .width(362.dp)
            .background(ConstellarrColors.Background.copy(alpha = 0.92f), shape)
            .border(1.dp, ConstellarrColors.GlassBorder, shape)
            .padding(horizontal = 16.dp, vertical = if (compact) 9.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Playback info", Modifier.weight(1f), style = ConstellarrType.Label, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.size(6.dp).background(if (paused) ConstellarrColors.MutedForeground else ConstellarrColors.Signal, CircleShape))
            Text(
                when {
                    paused -> "Paused"
                    waiting -> "Buffering"
                    else -> "Playing"
                },
                Modifier.padding(start = 6.dp),
                style = ConstellarrType.Label,
            )
        }
        InfoSection("Original file")
        InfoRow("Video", videoFormat(original?.codec, original?.width, original?.height, original?.frameRate))
        InfoRow("Color", details(rangeLabel(original?.rangeType), original?.bitDepth?.takeIf { it > 0 }?.let { "$it-bit" }))

        InfoSection("Now playing")
        InfoRow("Delivery", if (qualityBitrate == null) "Direct play" else "Converted · ${qualityBitrate / 1_000_000} Mbps limit")
        if (qualityBitrate != null) InfoRow("Reason", conversionReason ?: "Quality selection")
        InfoRow("Coded video", streamFormat(sample, original, qualityBitrate != null))
        if (qualityBitrate == null) baseLayer(original?.rangeType)?.let { InfoRow("Base layer", it) }
        InfoRow("Audio", details(codecName(sample?.audioCodec), sample?.audioChannels?.takeIf { it > 0 }?.let { "$it ch" }))
        InfoRow("Passthrough", if (passthrough) "Requested" else "Off")
        val network = rate?.let { String.format(Locale.US, "%.1f Mbps", it) }
        InfoRow("Network", network ?: if (sample?.receivedBytes == null) UNKNOWN else "Measuring…")
        InfoRow(
            "Frames",
            details(sample?.displayedFrames?.let { "$it shown" }, sample?.lostFrames?.let { "$it lost" }),
        )
        InfoRow("Screen now", device?.currentMode.label())

        InfoSection("TV support", "Reported by Android")
        InfoRow("Top mode", device?.highestMode.label())
        InfoRow("HDR", device?.hdrFormats.formats())
        InfoRow("HW video", device?.hardwareVideo.formats())
        InfoRow("Audio codecs", device?.audioDecoders.formats())
        if (!compact) Text("Back to close", Modifier.padding(top = 5.dp), style = ConstellarrType.Caption)
    }
}

@Composable
private fun InfoSection(title: String, note: String? = null) {
    Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(ConstellarrColors.BorderStrong))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = ConstellarrType.Label, fontWeight = FontWeight.Bold)
        if (note != null) Text(note, style = ConstellarrType.Caption)
    }
}

@Composable
private fun InfoRow(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(name, Modifier.width(91.dp), style = ConstellarrType.Caption)
        Text(
            value,
            modifier = Modifier.weight(1f),
            style = ConstellarrType.Figures,
            color = ConstellarrColors.Foreground,
            textAlign = TextAlign.End,
            lineHeight = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
