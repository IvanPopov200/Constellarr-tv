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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.videolan.libvlc.Dialog
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val STREAM_URL_REGEX = Regex("""[a-zA-Z][a-zA-Z0-9+.-]*://[^\s'"]+""")
private const val DISABLED_TRACK_ID = -1
private const val SUBTITLE_SLAVE_PRIORITY = 4

// How long a new player waits for the previous one to let go of the hardware decoder.
private const val TEARDOWN_WAIT_MS = 4_000L

// How far libVLC reads on, rather than opening a new HTTP request, to reach data ahead of what it has
// downloaded. Its default is 16 kB. A film with many audio tracks has more than that between two frames
// of the track that plays, so each frame cost a new request (about 0.2 s) and playback could not keep up
// for the first 20 seconds. Reading 1 MiB takes less time on a home network than one new request.
private const val PREFETCH_SEEK_THRESHOLD_BYTES = 1_048_576

// libVLC names tracks "Title - [Language]" or "Track 1 - [Language]".
private val TRACK_LANGUAGE_REGEX = Regex("""\[([^\]]+)]\s*$""")

// Stream addresses carry Jellyfin access tokens; strip any URL before exposing an error message.
fun redactStreamUrls(message: String): String = STREAM_URL_REGEX.replace(message, "the stream")

// Takes (id, name) pairs so the mapping stays testable without libVLC's native classes.
internal fun mapVlcTracks(tracks: List<Pair<Int, String?>>, selectedId: Int): List<PlayerTrack> =
    tracks
        .filter { (id, _) -> id != DISABLED_TRACK_ID }
        .mapIndexed { index, (id, name) ->
            val label = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Track ${index + 1}"
            PlayerTrack(
                id = id.toString(),
                label = label,
                language = TRACK_LANGUAGE_REGEX.find(label)?.groupValues?.get(1)?.trim().orEmpty(),
                selected = id == selectedId,
            )
        }

private fun Array<MediaPlayer.TrackDescription>?.toEntries(): List<Pair<Int, String?>> =
    this?.map { it.id to it.name }.orEmpty()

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
        val options = arrayListOf(
            "--network-caching=1500",
            "--avcodec-fast",
            "--prefetch-seek-threshold=$PREFETCH_SEEK_THRESHOLD_BYTES",
        ).apply {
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
    val lifecycleOwner = LocalLifecycleOwner.current

    val handle = remember(session) {
        object : PlaybackEngineHandle {
            override fun stats(): PlaybackStats? = session.stats()

            override fun seek(seconds: Double) {
                if (session.released.get()) return
                val targetMs = max(0L, (seconds * 1000.0).roundToLong())
                session.mediaPlayer.setTime(targetMs, false)
                session.pausedSeek.onSeek(targetMs)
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
                trackId.toIntOrNull()?.let { session.mediaPlayer.setAudioTrack(it) }
            }

            override fun selectSubtitleTrack(trackId: String?) {
                if (session.released.get()) return
                session.mediaPlayer.setSpuTrack(trackId?.toIntOrNull() ?: DISABLED_TRACK_ID)
            }

            override fun setSubtitleDelay(milliseconds: Int): Boolean =
                !session.released.get() && session.mediaPlayer.setSpuDelay(milliseconds * 1_000L)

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
            val player = session.mediaPlayer
            val audio = mapVlcTracks(player.audioTracks.toEntries(), player.audioTrack)
            val subtitles = mapVlcTracks(player.spuTracks.toEntries(), player.spuTrack)
            latestCallbacks.onTracks(PlayerTracks(audio = audio, subtitles = subtitles))
        }

        fun fail(rawMessage: String) {
            if (session.released.get()) return
            session.failed = true
            latestCallbacks.onError(redactStreamUrls(rawMessage))
        }

        // After the activity comes back the video track is selected again, but a paused libVLC decodes
        // nothing new: seeking to where it stands puts the frame back on screen.
        fun showFrameAfterReturn() {
            if (!session.refreshFrameAfterReturn) return
            session.refreshFrameAfterReturn = false
            if (!session.mediaPlayer.isPlaying) {
                session.mediaPlayer.setTime(session.lastTimeMs, false)
            }
        }

        fun emitSettledSeek() {
            val targetMs = session.pausedSeek.settle(playing = session.mediaPlayer.isPlaying) ?: return
            session.lastTimeMs = targetMs
            latestCallbacks.onProgress(targetMs / 1000.0)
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
                    session.pausedSeek.onTimeChanged()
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
                    if (event.buffering >= 100f) emitSettledSeek()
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
                    emitSettledSeek()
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
                    // Switching the video track off arrives as the same event with id -1.
                    if (
                        event.type == MediaPlayer.Event.ESSelected &&
                        event.esChangedType == IMedia.Track.Type.Video &&
                        event.esChangedID != DISABLED_TRACK_ID
                    ) {
                        showFrameAfterReturn()
                    }
                }
            }
        }

        latestOnHandleReady(handle)

        onDispose {
            session.release()
        }
    }

    // libVLC lets go of the video surface when the activity stops (TV standby, the Home button) and does
    // not take it back by itself. Without attaching again on start, the film returns as sound over a
    // black screen.
    DisposableEffect(session, videoLayout, lifecycleOwner) {
        val layout = videoLayout
        fun attach() {
            if (layout == null || session.released.get()) return
            if (session.mediaPlayer.vlcVout.areViewsAttached()) return
            session.mediaPlayer.attachViews(layout, null, true, false)
            session.mediaPlayer.videoScale = fit.toVlcScaleType()
        }
        fun detach() {
            if (!session.released.get()) {
                session.mediaPlayer.detachViews()
            }
        }
        // A new observer is first brought up to the current state, which attaches the views right away.
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> attach()
                Lifecycle.Event.ON_STOP -> {
                    session.refreshFrameAfterReturn = session.hasLoadedMedia
                    detach()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            detach()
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

        // The previous player is torn down off the main thread; give it a moment to free the decoder.
        withContext(Dispatchers.IO) { VlcTeardown.awaitIdle(TEARDOWN_WAIT_MS) }
        if (session.released.get()) return@LaunchedEffect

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

    val pausedSeek = PausedSeekClock()

    @Volatile
    var refreshFrameAfterReturn: Boolean = false

    @Volatile
    private var streamProxy: LocalStreamProxy? = null

    // Called on the main thread only while the info panel is visible. getMedia retains
    // the native media. Pair it with release even while tracks are still being discovered.
    fun stats(): PlaybackStats? {
        if (released.get() || !hasLoadedMedia) return null
        val media = mediaPlayer.media ?: return null
        try {
            val counters = media.stats
            // Media caches the first nonempty track list. On HLS it can contain only
            // subtitles before the first segment renders, even after a video ID is set.
            var video: IMedia.VideoTrack? = null
            var audio: IMedia.AudioTrack? = null
            if ((counters?.displayedPictures ?: 0) > 0) {
                val videoId = mediaPlayer.videoTrack
                val audioId = mediaPlayer.audioTrack
                for (i in 0 until media.trackCount) {
                    when (val track = media.getTrack(i)) {
                        is IMedia.VideoTrack -> if (track.id == videoId && videoId != DISABLED_TRACK_ID) video = track
                        is IMedia.AudioTrack -> if (track.id == audioId && audioId != DISABLED_TRACK_ID) audio = track
                    }
                }
            }
            return PlaybackStats(
                videoCodec = video?.codec,
                width = video?.width,
                height = video?.height,
                frameRate = video?.takeIf { it.frameRateDen > 0 }?.let { it.frameRateNum.toDouble() / it.frameRateDen },
                audioCodec = audio?.codec,
                audioChannels = audio?.channels,
                displayedFrames = counters?.displayedPictures,
                lostFrames = counters?.lostPictures,
                receivedBytes = streamProxy?.receivedBytes,
            )
        } finally {
            media.release()
        }
    }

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
        pausedSeek.reset()
        refreshFrameAfterReturn = false
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        mediaPlayer.setEventListener(null)
        Dialog.setCallbacks(libVlc, null)
        safely { mediaPlayer.detachViews() }
        val proxy = streamProxy
        streamProxy = null
        // stop() waits for libVLC's input and decoder threads. When they are stalled that takes seconds,
        // which on the main thread freezes the screen and ends in an ANR.
        VlcTeardown.run {
            safely { mediaPlayer.stop() }
            safely { mediaPlayer.release() }
            safely { libVlc.release() }
            safely { proxy?.close() }
        }
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // Native release may throw if teardown raced with a fatal decoder error.
        }
    }
}

// libVLC 3 sends time events only while it plays. Without this, a seek made while paused never reaches
// the progress callback, and the resume point reported on exit is the position before the seek. It holds
// the seek target until libVLC reports a time of its own, or settles on the target without playing.
internal class PausedSeekClock {
    private var pendingMs: Long? = null

    fun onSeek(targetMs: Long) {
        pendingMs = targetMs
    }

    fun onTimeChanged() {
        pendingMs = null
    }

    // Called when buffering completes and when playback pauses. Returns the target to report, once.
    fun settle(playing: Boolean): Long? {
        if (playing) return null
        return pendingMs.also { pendingMs = null }
    }

    fun reset() {
        pendingMs = null
    }
}

// Runs libVLC teardown on its own thread and lets the next player wait for it, within a limit.
private object VlcTeardown {
    private val pending = ConcurrentLinkedQueue<CountDownLatch>()

    fun run(block: () -> Unit) {
        val done = CountDownLatch(1)
        pending.add(done)
        thread(name = "vlc-teardown", isDaemon = true) {
            try {
                block()
            } finally {
                pending.remove(done)
                done.countDown()
            }
        }
    }

    fun awaitIdle(timeoutMs: Long) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        for (latch in pending.toList()) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L || !latch.await(remaining, TimeUnit.NANOSECONDS)) return
        }
    }
}
