package app.constellarr.tv.player

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.videolan.libvlc.Dialog
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToLong

private val STREAM_URL_REGEX = Regex("""[a-zA-Z][a-zA-Z0-9+.-]*://[^\s'"]+""")
private const val DISABLED_TRACK_ID = "-1"
private const val SUBTITLE_SLAVE_PRIORITY = 4

// Stream addresses carry Jellyfin access tokens; strip any URL before exposing an error message.
fun redactStreamUrls(message: String): String = STREAM_URL_REGEX.replace(message, "the stream")

internal fun mapVlcTracks(tracks: Array<IMedia.Track>?): List<PlayerTrack> {
    if (tracks == null) return emptyList()
    return tracks.asSequence()
        .filter { track ->
            val id = track.id?.trim()
            !id.isNullOrEmpty() && id != DISABLED_TRACK_ID
        }
        .mapIndexed { index, track ->
            val label = track.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: track.description?.trim()?.takeIf { it.isNotEmpty() }
                ?: track.language?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Track ${index + 1}"
            PlayerTrack(
                id = track.id,
                label = label,
                language = track.language?.trim().orEmpty(),
                selected = track.selected,
            )
        }
        .toList()
}

private fun PlaybackFit.toVlcScaleType(): MediaPlayer.ScaleType = when (this) {
    PlaybackFit.Contain -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
    PlaybackFit.Cover -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
}

@Composable
fun VlcEngineView(
    source: String,
    paused: Boolean,
    callbacks: EngineCallbacks,
    modifier: Modifier = Modifier,
    startPositionSeconds: Double = 0.0,
    rate: Float = 1f,
    fit: PlaybackFit = PlaybackFit.Contain,
    audioPassthrough: Boolean = false,
    externalSubtitles: List<ExternalSubtitle> = emptyList(),
    onHandleReady: (PlaybackEngineHandle) -> Unit = {},
) {
    val context = LocalContext.current
    val latestCallbacks by rememberUpdatedState(callbacks)
    val latestOnHandleReady by rememberUpdatedState(onHandleReady)

    val session = remember(context, audioPassthrough) {
        val options = arrayListOf("--network-caching=1500", "--avcodec-fast").apply {
            if (audioPassthrough) {
                add("--aout=audiotrack")
            }
        }
        val libVlc = LibVLC(context.applicationContext, options)
        val mediaPlayer = MediaPlayer(libVlc).apply {
            setAudioDigitalOutputEnabled(audioPassthrough)
        }
        VlcSession(libVlc = libVlc, mediaPlayer = mediaPlayer)
    }

    var videoLayout by remember { mutableStateOf<VLCVideoLayout?>(null) }

    val handle = remember(session) {
        object : PlaybackEngineHandle {
            override fun seek(seconds: Double) {
                if (session.released.get()) return
                val targetMs = max(0L, (seconds * 1000.0).roundToLong())
                session.mediaPlayer.setTime(targetMs, false)
            }

            override fun play() {
                if (session.released.get()) return
                session.mediaPlayer.play()
            }

            override fun pause() {
                if (session.released.get()) return
                session.mediaPlayer.pause()
            }

            override fun selectAudioTrack(trackId: String) {
                if (session.released.get()) return
                session.mediaPlayer.selectTrack(trackId)
            }

            override fun selectSubtitleTrack(trackId: String?) {
                if (session.released.get()) return
                if (trackId.isNullOrBlank() || trackId == DISABLED_TRACK_ID) {
                    session.mediaPlayer.unselectTrackType(IMedia.Track.Type.Text)
                } else {
                    session.mediaPlayer.selectTrack(trackId)
                }
            }

            override fun setRate(rate: Float) {
                if (session.released.get()) return
                session.mediaPlayer.rate = rate.coerceIn(0.25f, 4f)
            }

            override fun setFit(fit: PlaybackFit) {
                if (session.released.get()) return
                session.mediaPlayer.videoScale = fit.toVlcScaleType()
            }

            override fun release() {
                session.release()
            }
        }
    }

    DisposableEffect(session) {
        fun emitTracks() {
            if (session.released.get()) return
            val audio = mapVlcTracks(session.mediaPlayer.getTracks(IMedia.Track.Type.Audio))
            val subtitles = mapVlcTracks(session.mediaPlayer.getTracks(IMedia.Track.Type.Text))
            latestCallbacks.onTracks(PlayerTracks(audio = audio, subtitles = subtitles))
        }

        fun fail(rawMessage: String) {
            if (session.released.get()) return
            session.failed = true
            latestCallbacks.onError(redactStreamUrls(rawMessage))
        }

        // Reject certificate/security prompts and dismiss login prompts so tokens are never sent to untrusted hosts.
        Dialog.setCallbacks(
            session.libVlc,
            object : Dialog.Callbacks {
                override fun onDisplay(dialog: Dialog.ErrorMessage) {
                    val text = dialog.text?.trim()?.takeIf { it.isNotEmpty() }
                        ?: dialog.title?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "Playback failed."
                    fail(text)
                }

                override fun onDisplay(dialog: Dialog.LoginDialog) {
                    dialog.dismiss()
                }

                override fun onDisplay(dialog: Dialog.QuestionDialog) {
                    dialog.dismiss()
                    fail("Playback refused an untrusted certificate or security prompt.")
                }

                override fun onDisplay(dialog: Dialog.ProgressDialog) = Unit
                override fun onCanceled(dialog: Dialog) = Unit
                override fun onProgressUpdate(dialog: Dialog.ProgressDialog) = Unit
            },
        )

        session.mediaPlayer.setEventListener { event ->
            if (session.released.get()) return@setEventListener
            when (event.type) {
                MediaPlayer.Event.LengthChanged -> {
                    val lengthMs = event.lengthChanged
                    if (lengthMs > 0L) {
                        session.knownLengthMs = lengthMs
                        latestCallbacks.onDuration(lengthMs / 1000.0)
                    }
                }

                MediaPlayer.Event.TimeChanged -> {
                    val timeMs = event.timeChanged
                    session.lastTimeMs = timeMs
                    if (session.knownLengthMs <= 0L) {
                        val lengthMs = session.mediaPlayer.length
                        if (lengthMs > 0L) {
                            session.knownLengthMs = lengthMs
                            latestCallbacks.onDuration(lengthMs / 1000.0)
                        }
                    }
                    latestCallbacks.onProgress(timeMs / 1000.0)
                }

                MediaPlayer.Event.PositionChanged -> {
                    // Some containers report no length; infer duration from the position fraction.
                    if (session.knownLengthMs <= 0L && event.positionChanged > 0f && session.lastTimeMs > 0L) {
                        val estimatedSeconds = session.lastTimeMs.toDouble() / event.positionChanged.toDouble() / 1000.0
                        if (estimatedSeconds.isFinite() && estimatedSeconds > 0.0) {
                            latestCallbacks.onDuration(estimatedSeconds)
                        }
                    }
                }

                MediaPlayer.Event.Buffering -> {
                    latestCallbacks.onBufferingChanged(event.buffering < 100f)
                }

                MediaPlayer.Event.Playing -> {
                    val lengthMs = session.mediaPlayer.length
                    if (lengthMs > 0L && session.knownLengthMs <= 0L) {
                        session.knownLengthMs = lengthMs
                        latestCallbacks.onDuration(lengthMs / 1000.0)
                    }
                    latestCallbacks.onBufferingChanged(false)
                    latestCallbacks.onPlayingChanged(true)
                    emitTracks()
                }

                MediaPlayer.Event.Paused -> {
                    latestCallbacks.onPlayingChanged(false)
                }

                MediaPlayer.Event.EndReached,
                MediaPlayer.Event.Stopped,
                -> {
                    if (!session.failed && session.endedEmitted.compareAndSet(false, true)) {
                        latestCallbacks.onEnded()
                    }
                }

                MediaPlayer.Event.EncounteredError -> {
                    fail("Unable to play the stream.")
                }

                MediaPlayer.Event.ESAdded,
                MediaPlayer.Event.ESDeleted,
                MediaPlayer.Event.ESSelected,
                -> {
                    emitTracks()
                }
            }
        }

        latestOnHandleReady(handle)

        onDispose {
            session.release()
        }
    }

    DisposableEffect(session, videoLayout) {
        val layout = videoLayout
        if (layout != null && !session.released.get()) {
            session.mediaPlayer.attachViews(layout, null, true, false)
            session.mediaPlayer.videoScale = fit.toVlcScaleType()
        }
        onDispose {
            if (!session.released.get()) {
                session.mediaPlayer.detachViews()
            }
        }
    }

    // Apply startPositionSeconds strictly once per media load so recompositions never restart playback.
    LaunchedEffect(session, source, externalSubtitles) {
        if (session.released.get() || source.isBlank()) return@LaunchedEffect
        session.resetForNewMedia()

        val proxy = session.replaceProxy {
            if (!session.released.get() && !session.failed) {
                session.failed = true
                latestCallbacks.onError("Jellyfin redirected the media stream, which is blocked for security.")
            }
        }
        val proxiedSource = try {
            proxy.register(source)
        } catch (_: Throwable) {
            session.failed = true
            latestCallbacks.onError("Unable to prepare the media stream.")
            return@LaunchedEffect
        }
        val proxiedSubtitles = externalSubtitles.mapNotNull { subtitle ->
            if (subtitle.uri.isBlank()) return@mapNotNull null
            runCatching { proxy.register(subtitle.uri) }.getOrNull()
        }

        val media = Media(session.libVlc, Uri.parse(proxiedSource)).apply {
            if (startPositionSeconds.isFinite() && startPositionSeconds > 0.0) {
                addOption(String.format(Locale.US, ":start-time=%.3f", startPositionSeconds))
            }
            proxiedSubtitles.forEach { subtitleUri ->
                addSlave(IMedia.Slave(IMedia.Slave.Type.Subtitle, SUBTITLE_SLAVE_PRIORITY, subtitleUri))
            }
        }
        session.mediaPlayer.media = media
        media.release()
        session.mediaPlayer.rate = rate.coerceIn(0.25f, 4f)
        session.mediaPlayer.videoScale = fit.toVlcScaleType()
        session.hasLoadedMedia = true
        if (!paused) {
            session.mediaPlayer.play()
        }
    }

    LaunchedEffect(session, paused) {
        if (session.released.get() || !session.hasLoadedMedia) return@LaunchedEffect
        if (paused) {
            if (session.mediaPlayer.isPlaying) {
                session.mediaPlayer.pause()
            }
        } else {
            if (!session.mediaPlayer.isPlaying) {
                session.mediaPlayer.play()
            }
        }
    }

    LaunchedEffect(session, rate) {
        if (session.released.get()) return@LaunchedEffect
        session.mediaPlayer.rate = rate.coerceIn(0.25f, 4f)
    }

    LaunchedEffect(session, fit) {
        if (session.released.get()) return@LaunchedEffect
        session.mediaPlayer.videoScale = fit.toVlcScaleType()
    }

    AndroidView(
        factory = { ctx ->
            VLCVideoLayout(ctx).also { videoLayout = it }
        },
        modifier = modifier,
    )
}

private class VlcSession(
    val libVlc: LibVLC,
    val mediaPlayer: MediaPlayer,
) {
    val released = AtomicBoolean(false)
    val endedEmitted = AtomicBoolean(false)

    @Volatile
    var failed: Boolean = false

    @Volatile
    var knownLengthMs: Long = 0L

    @Volatile
    var lastTimeMs: Long = 0L

    @Volatile
    var hasLoadedMedia: Boolean = false

    @Volatile
    private var streamProxy: LocalStreamProxy? = null

    fun replaceProxy(onRedirectBlocked: () -> Unit): LocalStreamProxy {
        safely { streamProxy?.close() }
        return LocalStreamProxy(onRedirectBlocked = onRedirectBlocked).also {
            streamProxy = it
        }
    }

    fun resetForNewMedia() {
        failed = false
        endedEmitted.set(false)
        knownLengthMs = 0L
        lastTimeMs = 0L
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        mediaPlayer.setEventListener(null)
        Dialog.setCallbacks(libVlc, null)
        safely { mediaPlayer.stop() }
        safely { mediaPlayer.detachViews() }
        safely { mediaPlayer.release() }
        safely { libVlc.release() }
        safely { streamProxy?.close() }
        streamProxy = null
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // Native release may throw if teardown raced with a fatal decoder error.
        }
    }
}
