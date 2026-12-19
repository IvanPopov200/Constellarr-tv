package app.constellarr.tv.feature.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.ui.unit.sp
import app.constellarr.tv.core.ui.MarqueeButton
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.LocalContentColor as TvLocalContentColor
import androidx.tv.material3.Surface
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.PlayMethod
import app.constellarr.tv.core.api.PlaybackApi
import app.constellarr.tv.core.api.PlaybackPlan
import app.constellarr.tv.core.api.PlayStart
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.TvApi
import app.constellarr.tv.core.api.isConversionRequired
import app.constellarr.tv.core.api.isPasswordRequired
import app.constellarr.tv.core.api.sendsInTheClear
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.TvConfirmDialog
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.formatClock
import app.constellarr.tv.core.ui.tvDpadTextNavigation
import app.constellarr.tv.player.EngineCallbacks
import app.constellarr.tv.player.ExternalSubtitle as PlayerExternalSubtitle
import app.constellarr.tv.player.PlaybackEngineHandle
import app.constellarr.tv.player.PlaybackReporter
import app.constellarr.tv.player.PlayerTracks
import app.constellarr.tv.player.VideoProblem
import app.constellarr.tv.player.VlcEngineView
import app.constellarr.tv.player.VlcFontCache
import app.constellarr.tv.player.videoProblemOnThisDevice
import kotlin.math.max
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class DrawerPanel {
    Audio,
    Subtitles,
    Quality,
}

private data class CleartextPrompt(
    val title: String,
    val message: String,
    val deferred: CompletableDeferred<Boolean>,
)

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private fun FocusRequester.requestFocusSafely() {
    try {
        requestFocus()
    } catch (_: IllegalStateException) {
        // Focus node may not be attached yet during rapid state transitions.
    }
}

@Composable
fun PlayerScreen(
    target: PlaybackTarget,
    signedIn: SessionState.SignedIn,
    audioPassthrough: Boolean,
    onPlayNextEpisode: (String, String) -> Unit,
    onClose: () -> Unit,
    initialStartSeconds: Double? = null,
) {
    val context = LocalContext.current
    val view = LocalView.current

    // Keep the TV display awake while the player is on screen.
    DisposableEffect(context, view) {
        val window = context.findActivity()?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val previousKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            view.keepScreenOn = previousKeepScreenOn
        }
    }

    var qualityBitrate by remember(target) { mutableStateOf<Long?>(null) }
    var conversionReason by remember(target) { mutableStateOf<String?>(null) }
    var infoVisible by remember(target) { mutableStateOf(false) }
    // An explicit start (Resume or Start over chosen on a title page) skips the resume prompt.
    var startPosition by remember(target) { mutableStateOf(initialStartSeconds?.takeIf { it >= 0.0 }) }
    // "Resume" from Continue watching continues at Jellyfin's resume point without a second prompt.
    val autoResume = initialStartSeconds == PlayStart.RESUME
    var reloadNonce by remember(target) { mutableIntStateOf(0) }

    var loading by remember(target) { mutableStateOf(true) }
    var plan by remember(target) { mutableStateOf<PlaybackPlan?>(null) }
    var loadError by remember(target) { mutableStateOf<Throwable?>(null) }
    var videoProblem by remember(target) { mutableStateOf<VideoProblem?>(null) }
    var playOriginalAnyway by remember(target) { mutableStateOf(false) }
    var cleartextPrompt by remember { mutableStateOf<CleartextPrompt?>(null) }
    val fontsReady by VlcFontCache.ready.collectAsState()

    // Normally started with the app; this covers a player that opens before it ran.
    LaunchedEffect(Unit) { VlcFontCache.warmUp(context) }

    DisposableEffect(Unit) {
        onDispose {
            cleartextPrompt?.deferred?.complete(false)
        }
    }

    suspend fun confirmCleartextIfNeeded(url: String, title: String, subject: String): Boolean {
        if (!sendsInTheClear(url)) return true
        val deferred = CompletableDeferred<Boolean>()
        cleartextPrompt = CleartextPrompt(
            title = title,
            message = "This address ($url) uses unencrypted http:// across the internet. Your $subject would be sent in the clear. Continue anyway?",
            deferred = deferred,
        )
        return try {
            deferred.await()
        } finally {
            if (cleartextPrompt?.deferred === deferred) {
                cleartextPrompt = null
            }
        }
    }

    LaunchedEffect(target, signedIn.connection, qualityBitrate, reloadNonce) {
        loading = true
        loadError = null
        plan = null
        videoProblem = null
        try {
            val loaded = PlaybackApi.loadPlayback(
                client = signedIn.api,
                target = target,
                mayReach = { jellyfinUrl ->
                    confirmCleartextIfNeeded(
                        url = jellyfinUrl,
                        title = "Jellyfin is not encrypted",
                        subject = "Jellyfin sign-in and stream",
                    )
                },
                maxBitrate = qualityBitrate,
            )
            val original = loaded.originalVideo
            if (loaded.method == PlayMethod.DirectPlay && original != null) {
                videoProblem = withContext(Dispatchers.Default) {
                    videoProblemOnThisDevice(original.codec, original.width, original.height, original.dolbyVisionOnly)
                }
            }
            plan = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            loadError = e
        } finally {
            loading = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background),
    ) {
        val currentPlan = plan
        val currentError = loadError
        val currentProblem = videoProblem
        val originalVideo = currentPlan?.originalVideo
        val resumeSeconds = currentPlan?.let { selectResumePoint(it.resumeSeconds, it.durationSeconds) } ?: 0.0

        when {
            loading -> {
                BackHandler(onBack = onClose)
                PlayerNoticeScreen(
                    title = "Getting the stream ready",
                    message = if (qualityBitrate == null) "Connecting to Jellyfin…" else "Preparing converted stream…",
                    busy = true,
                    primaryLabel = null,
                    onPrimary = null,
                    secondaryLabel = null,
                    onSecondary = null,
                    onClose = onClose,
                )
            }

            currentError != null && isPasswordRequired(currentError) -> {
                BackHandler(onBack = onClose)
                JellyfinPasswordDialog(
                    note = currentError.message ?: "Enter your Jellyfin password once to start playback.",
                    onSubmit = { password ->
                        val allowed = confirmCleartextIfNeeded(
                            url = signedIn.connection.serverUrl,
                            title = "Server is not encrypted",
                            subject = "Jellyfin password",
                        )
                        if (!allowed) return@JellyfinPasswordDialog false
                        PlaybackApi.connectPlayback(signedIn.api, password)
                        true
                    },
                    onConnected = { reloadNonce++ },
                    onClose = onClose,
                )
            }

            currentError != null -> {
                BackHandler(onBack = onClose)
                val needsConversion = isConversionRequired(currentError)
                val note = if (currentError is ApiError) {
                    currentError.message
                } else {
                    "Something went wrong while getting the stream ready."
                }
                PlayerNoticeScreen(
                    title = "This title cannot play right now",
                    message = note,
                    busy = false,
                    primaryLabel = if (needsConversion) "Play converted stream (8 Mbps)" else "Try again",
                    onPrimary = {
                        if (needsConversion) {
                            conversionReason = "Disc folder"
                            qualityBitrate = CONVERTED_FALLBACK_BITRATE
                        } else {
                            reloadNonce++
                        }
                    },
                    secondaryLabel = null,
                    onSecondary = null,
                    onClose = onClose,
                )
            }

            currentPlan != null && currentProblem != null && originalVideo != null && !playOriginalAnyway -> {
                BackHandler(onBack = onClose)
                val notice = videoProblemNotice(currentProblem, originalVideo)
                PlayerNoticeScreen(
                    title = notice.title,
                    message = notice.message,
                    busy = false,
                    primaryLabel = "Play converted stream (8 Mbps)",
                    onPrimary = {
                        conversionReason = when (currentProblem) {
                            VideoProblem.NoHardwareDecoder -> "No hardware decoder"
                            VideoProblem.DolbyVisionOnly -> "Dolby Vision only"
                        }
                        qualityBitrate = CONVERTED_FALLBACK_BITRATE
                    },
                    secondaryLabel = "Play the original anyway",
                    onSecondary = { playOriginalAnyway = true },
                    onClose = onClose,
                )
            }

            currentPlan != null && startPosition == null && !autoResume && resumeSeconds > 0.0 -> {
                BackHandler(onBack = onClose)
                PlayerNoticeScreen(
                    title = currentPlan.title.ifBlank { "Resume playback" },
                    subtitle = currentPlan.subtitle,
                    message = "You stopped at ${formatClock(resumeSeconds)}.",
                    busy = false,
                    primaryLabel = "Resume from ${formatClock(resumeSeconds)}",
                    onPrimary = { startPosition = resumeSeconds },
                    secondaryLabel = "Start over",
                    onSecondary = { startPosition = 0.0 },
                    onClose = onClose,
                )
            }

            currentPlan != null && !fontsReady -> {
                BackHandler(onBack = onClose)
                PlayerNoticeScreen(
                    title = "Getting the player ready",
                    message = "Preparing subtitle fonts. This takes about a minute and only happens once.",
                    busy = true,
                    primaryLabel = null,
                    onPrimary = null,
                    secondaryLabel = null,
                    onSecondary = null,
                    onClose = onClose,
                )
            }

            currentPlan != null -> {
                key(currentPlan.playSessionId) {
                    ActivePlaybackView(
                        target = target,
                        plan = currentPlan,
                        signedIn = signedIn,
                        startPosition = startPosition ?: if (autoResume) resumeSeconds else 0.0,
                        qualityBitrate = qualityBitrate,
                        audioPassthrough = audioPassthrough,
                        infoVisible = infoVisible,
                        onInfoChange = { infoVisible = it },
                        conversionReason = conversionReason,
                        onQualityChange = { nextQuality, position, reason ->
                            startPosition = position
                            conversionReason = reason
                            qualityBitrate = nextQuality
                        },
                        onRetry = { position ->
                            startPosition = position
                            reloadNonce++
                        },
                        onPlayNextEpisode = onPlayNextEpisode,
                        onClose = onClose,
                    )
                }
            }
        }

        val prompt = cleartextPrompt
        if (prompt != null) {
            TvConfirmDialog(
                title = prompt.title,
                message = prompt.message,
                confirmLabel = "Continue anyway",
                cancelLabel = "Cancel",
                destructive = true,
                onConfirm = { prompt.deferred.complete(true) },
                onDismiss = { prompt.deferred.complete(false) },
            )
        }
    }
}

@Composable
private fun ActivePlaybackView(
    target: PlaybackTarget,
    plan: PlaybackPlan,
    signedIn: SessionState.SignedIn,
    startPosition: Double,
    qualityBitrate: Long?,
    audioPassthrough: Boolean,
    infoVisible: Boolean,
    onInfoChange: (Boolean) -> Unit,
    conversionReason: String?,
    onQualityChange: (Long?, Double, String?) -> Unit,
    onRetry: (Double) -> Unit,
    onPlayNextEpisode: (String, String) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Dedicated scope outlives composition leave so the final Stopped report drains to Jellyfin.
    val reporter = remember(plan.playSessionId) {
        val reportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        PlaybackReporter(
            send = { event, state ->
                PlaybackApi.reportPlayback(
                    playback = plan,
                    event = event.toApiEvent(),
                    state = state.toApiState(),
                    httpClient = signedIn.api.client,
                )
            },
            initialPositionSeconds = startPosition,
            scope = reportScope,
        )
    }

    var engineHandle by remember { mutableStateOf<PlaybackEngineHandle?>(null) }
    var paused by remember { mutableStateOf(false) }
    // Kept in a state holder so 250ms progress ticks don't recompose ActivePlaybackView when the HUD is hidden.
    val positionState = remember { mutableDoubleStateOf(startPosition) }
    var seekRevision by remember { mutableIntStateOf(0) }
    var duration by remember { mutableStateOf(plan.durationSeconds) }
    var tracks by remember { mutableStateOf(PlayerTracks()) }
    var started by remember { mutableStateOf(false) }

    // The viewer's earlier audio and subtitle choices, applied as libVLC reports its tracks. Once the
    // viewer picks a track here, that pick stands for the rest of this playback.
    val trackMemory = remember(context) { TrackMemoryStore.get(context) }
    val seriesId = (target as? PlaybackTarget.Episode)?.seriesId
    val described = remember(tracks, plan) { describeTracks(tracks, plan.audioStreams, plan.subtitleStreams) }
    var audioPicked by remember { mutableStateOf(false) }
    var subtitlePicked by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }

    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var delayMs by remember { mutableIntStateOf(0) }
    var openDrawer by remember { mutableStateOf<DrawerPanel?>(null) }
    var seekBarFocused by remember { mutableStateOf(false) }
    var upNextFocused by remember { mutableStateOf(false) }
    var upNext by remember(target) { mutableStateOf<UpNextEpisode?>(null) }

    val canvasFocusRequester = remember { FocusRequester() }
    val playPauseFocusRequester = remember { FocusRequester() }

    val latestOnClose by rememberUpdatedState(onClose)
    val latestOnPlayNext by rememberUpdatedState(onPlayNextEpisode)

    fun wakeOverlay() {
        controlsVisible = true
        interactionTick++
    }

    fun toggleInfo() {
        onInfoChange(!infoVisible)
        if (!infoVisible) controlsVisible = false
    }

    fun seekBy(deltaSeconds: Double) {
        val next = clampSeekTarget(positionState.doubleValue + deltaSeconds, duration)
        engineHandle?.seek(next)
        positionState.doubleValue = next
        seekRevision++
        waiting = true
        reporter.onSeeked()
        wakeOverlay()
    }

    fun seekTo(targetSeconds: Double) {
        val next = clampSeekTarget(targetSeconds, duration)
        engineHandle?.seek(next)
        positionState.doubleValue = next
        seekRevision++
        waiting = true
        reporter.onSeeked()
        wakeOverlay()
    }

    fun setPausedState(shouldPause: Boolean) {
        paused = shouldPause
        if (shouldPause) {
            engineHandle?.pause()
        } else {
            engineHandle?.play()
        }
        wakeOverlay()
    }

    fun failPlayback() {
        if (failed) return
        reporter.onFailed()
        failed = true
        openDrawer = null
        controlsVisible = false
        // A stalled engine keeps reading and holding the decoder behind the notice; let it go.
        engineHandle?.release()
    }

    // The clock has not moved since the start or the last seek: say so rather than spin without end.
    LaunchedEffect(waiting, paused, failed, interactionTick) {
        if (!waiting || paused || failed) return@LaunchedEffect
        delay(PLAYBACK_STALL_TIMEOUT_MS)
        failPlayback()
    }

    // Fetch next playable episode in background for TV episodes.
    LaunchedEffect(target, signedIn.connection) {
        upNext = null
        if (target is PlaybackTarget.Episode) {
            try {
                val series = TvApi.getSeries(signedIn.api, target.seriesId)
                upNext = findNextPlayableEpisode(series, target.episodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Up Next is opportunistic; never interrupt active playback on failure.
            }
        }
    }

    // Flush progress when app moves to background, and stop reporting on dispose.
    DisposableEffect(lifecycleOwner, reporter) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                paused = true
                engineHandle?.pause()
                reporter.onBackground()
                // Coming back, the film is paused: show the controls that say so.
                controlsVisible = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            reporter.stop()
        }
    }

    // System media session for hardware media remote keys.
    PlayerMediaSessionEffect(
        context = context,
        plan = plan,
        paused = paused,
        started = started,
        failed = failed,
        waiting = waiting,
        seekRevision = seekRevision,
        positionProvider = { positionState.doubleValue },
        onPlay = { setPausedState(false) },
        onPause = { setPausedState(true) },
        onFastForward = { seekBy(SEEK_STEP_SECONDS) },
        onRewind = { seekBy(-SEEK_STEP_SECONDS) },
        onSeekTo = { seekTo(it) },
        onStop = { latestOnClose() },
    )

    // Auto-hide controls after 4s while actively playing with drawer closed.
    LaunchedEffect(controlsVisible, paused, openDrawer, started, failed, interactionTick) {
        if (!controlsVisible || paused || openDrawer != null || !started || failed) return@LaunchedEffect
        delay(OVERLAY_AUTO_HIDE_MS)
        controlsVisible = false
    }

    // Route focus cleanly when switching between overlay and hidden canvas.
    LaunchedEffect(controlsVisible, openDrawer, failed) {
        if (failed || openDrawer != null) return@LaunchedEffect
        if (controlsVisible) {
            playPauseFocusRequester.requestFocusSafely()
        } else {
            canvasFocusRequester.requestFocusSafely()
        }
    }

    BackHandler(enabled = !failed) {
        when {
            openDrawer != null -> openDrawer = null
            infoVisible -> onInfoChange(false)
            controlsVisible -> controlsVisible = false
            else -> latestOnClose()
        }
    }

    LaunchedEffect(described, engineHandle, audioPicked, subtitlePicked) {
        val handle = engineHandle ?: return@LaunchedEffect
        if (audioPicked && subtitlePicked) return@LaunchedEffect
        if (described.audio.isEmpty() && described.subtitles.isEmpty()) return@LaunchedEffect
        val selection = chooseTracks(described, trackMemory.current(), seriesId)
        if (!audioPicked) {
            selection.audioId?.let { id ->
                if (described.selectedAudio?.track?.id != id) handle.selectAudioTrack(id)
            }
        }
        if (!subtitlePicked) {
            val subtitleId = selection.subtitleId
            when {
                selection.subtitlesOff -> handle.selectSubtitleTrack(null)
                subtitleId != null && described.selectedSubtitle?.track?.id != subtitleId ->
                    handle.selectSubtitleTrack(subtitleId)
            }
        }
    }

    val externalSubtitles = remember(plan.externalSubtitles) {
        plan.externalSubtitles.map { PlayerExternalSubtitle(uri = it.uri, label = it.label) }
    }
    val showUpNext by remember(upNext, failed, openDrawer, duration) {
        derivedStateOf {
            upNext != null && !failed && openDrawer == null && shouldShowUpNext(positionState.doubleValue, duration)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background)
            .focusRequester(canvasFocusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                // Back goes through the BackHandler only. Handling the key here as well made one press
                // close the player and then act again on the screen underneath.
                if (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
                if (failed || keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = keyEvent.nativeKeyEvent.keyCode

                when (code) {
                    KeyEvent.KEYCODE_INFO -> {
                        if (openDrawer == null && keyEvent.nativeKeyEvent.repeatCount == 0) toggleInfo()
                        return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        setPausedState(!paused)
                        return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY -> {
                        setPausedState(false)
                        return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        setPausedState(true)
                        return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        seekBy(-SEEK_STEP_SECONDS)
                        return@onPreviewKeyEvent true
                    }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        seekBy(SEEK_STEP_SECONDS)
                        return@onPreviewKeyEvent true
                    }
                }

                if (openDrawer != null) return@onPreviewKeyEvent false

                if (!controlsVisible) {
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            if (upNextFocused) return@onPreviewKeyEvent false
                            setPausedState(!paused)
                            return@onPreviewKeyEvent true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            seekBy(-SEEK_STEP_SECONDS)
                            return@onPreviewKeyEvent true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            seekBy(SEEK_STEP_SECONDS)
                            return@onPreviewKeyEvent true
                        }
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                            wakeOverlay()
                            return@onPreviewKeyEvent true
                        }
                    }
                } else {
                    if (seekBarFocused) {
                        when (code) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                seekBy(-SEEK_STEP_SECONDS)
                                return@onPreviewKeyEvent true
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                seekBy(SEEK_STEP_SECONDS)
                                return@onPreviewKeyEvent true
                            }
                        }
                    }
                    interactionTick++
                }
                false
            },
    ) {
        VlcEngineView(
            source = plan.source,
            paused = paused,
            startPositionSeconds = startPosition,
            audioPassthrough = audioPassthrough,
            externalSubtitles = externalSubtitles,
            onHandleReady = { engineHandle = it },
            callbacks = EngineCallbacks(
                onDuration = { seconds ->
                    if (duration <= 0.0 && seconds.isFinite() && seconds > 0.0) {
                        duration = seconds
                    }
                },
                onProgress = { seconds ->
                    reporter.onTick(seconds)
                    positionState.doubleValue = seconds
                    waiting = false
                },
                onTracks = { nextTracks ->
                    tracks = nextTracks
                },
                onPlayingChanged = { isPlaying ->
                    paused = !isPlaying
                    if (isPlaying) {
                        // libVLC reports Playing before the first frame; only a clock tick ends the wait.
                        started = true
                        reporter.start()
                    }
                    reporter.onPausedChanged(!isPlaying)
                },
                onEnded = {
                    if (!started || !reporter.onEnded(duration)) {
                        failPlayback()
                    } else {
                        val nextEp = upNext
                        if (nextEp != null) {
                            latestOnPlayNext(nextEp.seriesId, nextEp.episodeId)
                        } else {
                            latestOnClose()
                        }
                    }
                },
                onError = { _ -> failPlayback() },
            ),
            modifier = Modifier.fillMaxSize(),
        )

        // Wait on clock ticks rather than libVLC buffering events, which flicker during healthy playback.
        if (waiting && !paused && !failed) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(44.dp),
                strokeWidth = 3.dp,
                color = ConstellarrColors.Foreground,
            )
        }

        if (controlsVisible && !failed) {
            PlayerControlsOverlay(
                title = plan.title,
                subtitle = plan.subtitle,
                paused = paused,
                positionProvider = { positionState.doubleValue },
                duration = duration,
                tracks = described.forDisplay,
                qualityBitrate = qualityBitrate,
                playPauseFocusRequester = playPauseFocusRequester,
                onSeekBarFocusChanged = { seekBarFocused = it },
                onOpenAudio = {
                    wakeOverlay()
                    openDrawer = DrawerPanel.Audio
                },
                onOpenSubtitles = {
                    wakeOverlay()
                    openDrawer = DrawerPanel.Subtitles
                },
                onOpenQuality = {
                    wakeOverlay()
                    openDrawer = DrawerPanel.Quality
                },
                infoVisible = infoVisible,
                onToggleInfo = ::toggleInfo,
                onTogglePlayPause = { setPausedState(!paused) },
            )
        }

        if (infoVisible && !failed && openDrawer == null) {
            PlaybackInfo(
                original = plan.originalVideo,
                engine = engineHandle,
                qualityBitrate = qualityBitrate,
                conversionReason = conversionReason,
                passthrough = audioPassthrough,
                paused = paused,
                waiting = waiting,
                compact = controlsVisible,
                modifier = Modifier.align(if (showUpNext) Alignment.TopStart else Alignment.TopEnd).padding(
                    top = ConstellarrSpace.OverscanVertical,
                    start = ConstellarrSpace.OverscanHorizontal,
                    end = ConstellarrSpace.OverscanHorizontal,
                ),
            )
        }

        if (showUpNext && upNext != null) {
            val nextEp = upNext!!
            UpNextCard(
                upNext = nextEp,
                onFocusChanged = { upNextFocused = it },
                onClick = { onPlayNextEpisode(nextEp.seriesId, nextEp.episodeId) },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        end = ConstellarrSpace.OverscanHorizontal,
                        bottom = if (controlsVisible) 150.dp else ConstellarrSpace.OverscanVertical,
                    ),
            )
        }

        val drawer = openDrawer
        if (drawer != null && !failed) {
            PlayerSideDrawer(
                panel = drawer,
                tracks = described.forDisplay,
                qualityBitrate = qualityBitrate,
                onSelectAudio = { trackId ->
                    engineHandle?.selectAudioTrack(trackId)
                    audioPicked = true
                    described.audio.firstOrNull { it.track.id == trackId }?.let { picked ->
                        trackMemory.update {
                            it.withAudioChoice(seriesId, picked.traits.toChoice(), System.currentTimeMillis())
                        }
                    }
                    openDrawer = null
                    wakeOverlay()
                },
                delayMs = delayMs,
                onDelay = { value ->
                    val next = value.coerceIn(-10_000, 10_000)
                    if (engineHandle?.setSubtitleDelay(next) == true) delayMs = next
                },
                onSelectSubtitle = { trackId ->
                    engineHandle?.selectSubtitleTrack(trackId)
                    subtitlePicked = true
                    val choice = if (trackId == null) {
                        SubtitleChoice(off = true)
                    } else {
                        described.subtitles.firstOrNull { it.track.id == trackId }
                            ?.let { SubtitleChoice(track = it.traits.toChoice()) }
                    }
                    if (choice != null) {
                        val audioLanguage = described.selectedAudio?.traits?.language
                        trackMemory.update {
                            it.withSubtitleChoice(seriesId, choice, audioLanguage, System.currentTimeMillis())
                        }
                    }
                    openDrawer = null
                    wakeOverlay()
                },
                onSelectQuality = { nextQuality ->
                    openDrawer = null
                    if (nextQuality != qualityBitrate) {
                        onQualityChange(nextQuality, reporter.positionSeconds(), null)
                    } else {
                        wakeOverlay()
                    }
                },
                onDismiss = {
                    openDrawer = null
                    wakeOverlay()
                },
            )
        }

        if (failed) {
            BackHandler(onBack = onClose)
            val onOriginal = qualityBitrate == null
            PlayerNoticeScreen(
                title = if (onOriginal) "This file did not play on this TV" else "The converted stream did not play",
                message = if (onOriginal) {
                    "Jellyfin can convert it to a stream this TV plays. That takes work on the server and lowers the picture quality."
                } else {
                    "Check that this TV can reach your Jellyfin server, then try again."
                },
                busy = false,
                primaryLabel = if (onOriginal) "Play converted stream (8 Mbps)" else "Try again",
                onPrimary = {
                    if (onOriginal) {
                        onQualityChange(CONVERTED_FALLBACK_BITRATE, reporter.positionSeconds(), "Playback failed")
                    } else {
                        onRetry(reporter.positionSeconds())
                    }
                },
                secondaryLabel = if (onOriginal) "Try again" else null,
                onSecondary = if (onOriginal) {
                    { onRetry(reporter.positionSeconds()) }
                } else {
                    null
                },
                onClose = onClose,
            )
        }
    }
}

@Composable
private fun PlayerControlsOverlay(
    title: String,
    subtitle: String?,
    paused: Boolean,
    positionProvider: () -> Double,
    duration: Double,
    tracks: PlayerTracks,
    qualityBitrate: Long?,
    playPauseFocusRequester: FocusRequester,
    onSeekBarFocusChanged: (Boolean) -> Unit,
    onOpenAudio: () -> Unit,
    onOpenSubtitles: () -> Unit,
    onOpenQuality: () -> Unit,
    infoVisible: Boolean,
    onToggleInfo: () -> Unit,
    onTogglePlayPause: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        if (paused) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(75.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Pause,
                    contentDescription = "Paused",
                    tint = ConstellarrColors.Foreground,
                    modifier = Modifier.size(34.dp),
                )
            }
        }

        // Bottom on-screen display: title, seek bar (focused first: left/right seek 10 s, OK pauses), track chips.
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0f),
                        0.45f to Color.Black.copy(alpha = 0.6f),
                        1.0f to Color.Black.copy(alpha = 0.9f),
                    ),
                )
                .padding(start = 56.dp, end = 56.dp, top = 70.dp, bottom = 30.dp),
        ) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = title,
                    style = ConstellarrType.MediaTitle.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = ConstellarrType.Label.copy(fontSize = 12.sp, color = Color(0xFFD1D1D6)),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                }
            }
            PlayerSeekBar(
                positionProvider = positionProvider,
                duration = duration,
                onFocusChanged = onSeekBarFocusChanged,
                onClick = onTogglePlayPause,
                modifier = Modifier
                    .padding(top = 10.dp)
                    .fillMaxWidth()
                    .focusRequester(playPauseFocusRequester),
            )
            Row(
                modifier = Modifier.padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MarqueeButton(
                    label = if (paused) "Play" else "Pause",
                    icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    onClick = onTogglePlayPause,
                    height = 31.dp,
                )
                if (tracks.subtitles.isNotEmpty()) {
                    MarqueeButton(label = "Subtitles", icon = Icons.Rounded.Subtitles, onClick = onOpenSubtitles, height = 31.dp)
                }
                if (tracks.audio.size > 1) {
                    MarqueeButton(label = "Audio", icon = Icons.Rounded.Audiotrack, onClick = onOpenAudio, height = 31.dp)
                }
                MarqueeButton(label = qualityButtonLabel(qualityBitrate), icon = Icons.Rounded.Tune, onClick = onOpenQuality, height = 31.dp)
                MarqueeButton(
                    label = if (infoVisible) "Hide info" else "Playback info",
                    icon = Icons.Rounded.Info,
                    onClick = onToggleInfo,
                    height = 31.dp,
                )
            }
        }
    }
}

@Composable
private fun PlayerSeekBar(
    positionProvider: () -> Double,
    duration: Double,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val position = positionProvider()
    var focused by remember { mutableStateOf(false) }
    val fraction = if (duration.isFinite() && duration > 0.0 && position.isFinite()) {
        (position / duration).coerceIn(0.0, 1.0).toFloat()
    } else {
        0f
    }
    val remaining = if (duration.isFinite() && duration > 0.0) {
        max(0.0, duration - position)
    } else {
        Double.NaN
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            onClick = onClick,
            modifier = modifier
                .height(22.dp)
                .onFocusChanged { state ->
                    focused = state.isFocused
                    onFocusChanged(state.isFocused)
                },
            shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(ConstellarrRadius.Md)),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                pressedContainerColor = Color.Transparent,
            ),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 1f),
            glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.CenterStart,
            ) {
                val trackHeight = if (focused) 7.dp else 5.dp
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(trackHeight)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.25f)),
                ) {
                    if (fraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(fraction)
                                .background(ConstellarrColors.Foreground),
                        )
                    }
                }
                if (focused) {
                    val thumb = 15.dp
                    Box(
                        modifier = Modifier
                            .offset(x = (maxWidth * fraction - thumb / 2).coerceAtLeast(0.dp))
                            .size(thumb)
                            .clip(CircleShape)
                            .background(ConstellarrColors.Foreground),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = formatClock(position),
                style = ConstellarrType.Figures.copy(color = ConstellarrColors.Foreground, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold),
            )
            val rightClock = if (remaining.isFinite()) {
                "-${formatClock(remaining)} · ${formatClock(duration)}"
            } else {
                formatClock(duration)
            }
            Text(
                text = rightClock,
                style = ConstellarrType.Figures.copy(color = Color(0xFFD1D1D6), fontSize = 11.5.sp),
            )
        }
    }
}

@Composable
private fun UpNextCard(
    upNext: UpNextEpisode,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(ConstellarrRadius.Xl)
    Surface(
        onClick = onClick,
        modifier = modifier
            .widthIn(min = 280.dp, max = 440.dp)
            .onFocusChanged { onFocusChanged(it.isFocused) },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.GlassBackground,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Raised,
            focusedContentColor = ConstellarrColors.Foreground,
            pressedContainerColor = ConstellarrColors.Accent,
            pressedContentColor = ConstellarrColors.Foreground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, ConstellarrColors.GlassBorder), shape = shape),
            focusedBorder = Border(border = BorderStroke(2.dp, ConstellarrColors.Foreground), shape = shape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = ConstellarrSpace.Lg, vertical = ConstellarrSpace.Md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = formatUpNextLabel(upNext),
                    style = ConstellarrType.Label.copy(
                        color = ConstellarrColors.Foreground,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Play next",
                    style = ConstellarrType.Caption.copy(
                        color = ConstellarrColors.Signal,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                )
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(ConstellarrColors.Primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "Play next",
                    tint = ConstellarrColors.PrimaryForeground,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

private data class DrawerOption(
    val key: String,
    val label: String,
    val selected: Boolean,
    val onSelect: () -> Unit,
)

@Composable
private fun PlayerSideDrawer(
    panel: DrawerPanel,
    tracks: PlayerTracks,
    qualityBitrate: Long?,
    onSelectAudio: (String) -> Unit,
    delayMs: Int,
    onDelay: (Int) -> Unit,
    onSelectSubtitle: (String?) -> Unit,
    onSelectQuality: (Long?) -> Unit,
    onDismiss: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val title = when (panel) {
        DrawerPanel.Audio -> "Audio"
        DrawerPanel.Subtitles -> "Subtitles"
        DrawerPanel.Quality -> "Quality"
    }
    val options: List<DrawerOption> = when (panel) {
        DrawerPanel.Audio -> tracks.audio.map { track ->
            DrawerOption(
                key = track.id,
                label = track.label,
                selected = track.selected,
                onSelect = { onSelectAudio(track.id) },
            )
        }
        DrawerPanel.Subtitles -> {
            val anySelected = tracks.subtitles.any { it.selected }
            buildList {
                add(
                    DrawerOption(
                        key = "off",
                        label = "Off",
                        selected = !anySelected,
                        onSelect = { onSelectSubtitle(null) },
                    ),
                )
                if (anySelected) {
                    add(DrawerOption("earlier", "Earlier (−250 ms)", false) { onDelay(delayMs - 250) })
                    add(DrawerOption("later", "Later (+250 ms)", false) { onDelay(delayMs + 250) })
                    add(DrawerOption("reset", "Reset delay ($delayMs ms)", false) { onDelay(0) })
                }
                tracks.subtitles.forEach { track ->
                    add(
                        DrawerOption(
                            key = track.id,
                            label = track.label,
                            selected = track.selected,
                            onSelect = { onSelectSubtitle(track.id) },
                        ),
                    )
                }
            }
        }
        DrawerPanel.Quality -> QUALITY_OPTIONS.map { option ->
            DrawerOption(
                key = option.shortLabel,
                label = option.label,
                selected = option.maxBitrate == qualityBitrate,
                onSelect = { onSelectQuality(option.maxBitrate) },
            )
        }
    }

    val initialFocusIndex = remember(panel, options) {
        options.indexOfFirst { it.selected }.takeIf { it >= 0 } ?: 0
    }

    // The list opens with the chosen option in view. An option the lazy list has not laid out yet
    // cannot take focus, which left focus behind the drawer when a later track was the chosen one.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (initialFocusIndex - 2).coerceAtLeast(0))
    LaunchedEffect(panel) {
        repeat(10) {
            withFrameNanos { }
            val focused = try {
                focusRequester.requestFocus()
            } catch (_: IllegalStateException) {
                false
            }
            if (focused) return@LaunchedEffect
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.48f)),
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .width(360.dp)
                .fillMaxHeight()
                .background(ConstellarrColors.Raised)
                .border(1.dp, ConstellarrColors.BorderStrong)
                .padding(
                    horizontal = ConstellarrSpace.Xl,
                    vertical = ConstellarrSpace.OverscanVertical,
                ),
            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = ConstellarrType.MediaTitle,
                )
                PlayerIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Close $title",
                    onClick = onDismiss,
                )
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            ) {
                itemsIndexed(items = options, key = { _, item -> item.key }) { index, option ->
                    val optionShape = RoundedCornerShape(ConstellarrRadius.Md)
                    Surface(
                        onClick = option.onSelect,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (index == initialFocusIndex) Modifier.focusRequester(focusRequester) else Modifier,
                            ),
                        shape = ClickableSurfaceDefaults.shape(shape = optionShape),
                        colors = ClickableSurfaceDefaults.colors(
                            containerColor = if (option.selected) ConstellarrColors.Secondary else ConstellarrColors.Card,
                            contentColor = ConstellarrColors.Foreground,
                            focusedContainerColor = ConstellarrColors.Accent,
                            focusedContentColor = ConstellarrColors.Foreground,
                        ),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f, pressedScale = 0.99f),
                        border = ClickableSurfaceDefaults.border(
                            border = Border(
                                border = BorderStroke(
                                    1.dp,
                                    if (option.selected) ConstellarrColors.BorderStrong else ConstellarrColors.Border,
                                ),
                                shape = optionShape,
                            ),
                            focusedBorder = Border(
                                border = BorderStroke(2.dp, ConstellarrColors.Foreground),
                                shape = optionShape,
                            ),
                        ),
                        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ConstellarrSpace.Lg, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = option.label,
                                style = ConstellarrType.Label.copy(
                                    color = ConstellarrColors.Foreground,
                                    fontWeight = if (option.selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (option.selected) {
                                Spacer(modifier = Modifier.width(ConstellarrSpace.Sm))
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "Selected",
                                    tint = ConstellarrColors.Signal,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(44.dp),
        shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.GlassBackground,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Primary,
            focusedContentColor = ConstellarrColors.PrimaryForeground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f, pressedScale = 0.96f),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, ConstellarrColors.GlassBorder), shape = CircleShape),
            focusedBorder = Border(border = BorderStroke(2.dp, ConstellarrColors.Foreground), shape = CircleShape),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        val contentColor = TvLocalContentColor.current
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = contentColor,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun PlayerNoticeScreen(
    title: String,
    message: String?,
    busy: Boolean,
    primaryLabel: String?,
    onPrimary: (() -> Unit)?,
    secondaryLabel: String?,
    onSecondary: (() -> Unit)?,
    onClose: () -> Unit,
    subtitle: String? = null,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(title, primaryLabel) {
        focusRequester.requestFocusSafely()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background)
            .padding(
                horizontal = ConstellarrSpace.OverscanHorizontal,
                vertical = ConstellarrSpace.OverscanVertical,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 560.dp),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(32.dp),
                    strokeWidth = 3.dp,
                    color = ConstellarrColors.Signal,
                )
            }
            Text(
                text = title,
                style = ConstellarrType.PageTitle,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = ConstellarrType.Label.copy(color = ConstellarrColors.MutedForeground),
                )
            }
            if (!message.isNullOrBlank()) {
                Text(
                    text = message,
                    style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                )
            }
            Row(
                modifier = Modifier.padding(top = ConstellarrSpace.Sm),
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                var focusAssigned = false
                if (!primaryLabel.isNullOrBlank() && onPrimary != null) {
                    focusAssigned = true
                    TvPrimaryButton(
                        label = primaryLabel,
                        onClick = onPrimary,
                        modifier = Modifier.focusRequester(focusRequester),
                    )
                }
                if (!secondaryLabel.isNullOrBlank() && onSecondary != null) {
                    TvSecondaryButton(
                        label = secondaryLabel,
                        onClick = onSecondary,
                        modifier = if (!focusAssigned) {
                            focusAssigned = true
                            Modifier.focusRequester(focusRequester)
                        } else {
                            Modifier
                        },
                    )
                }
                TvSecondaryButton(
                    label = "Close",
                    onClick = onClose,
                    modifier = if (!focusAssigned) Modifier.focusRequester(focusRequester) else Modifier,
                )
            }
        }
    }
}

// Password stays only in ephemeral field state, clears immediately on submit, and is never persisted.
@Composable
private fun JellyfinPasswordDialog(
    note: String,
    onSubmit: suspend (String) -> Boolean,
    onConnected: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val fieldFocus = remember { FocusRequester() }
    val dialogShape = RoundedCornerShape(ConstellarrRadius.Xl)

    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        fieldFocus.requestFocusSafely()
    }

    fun submit() {
        if (password.isEmpty() || busy) return
        val sent = password
        password = ""
        busy = true
        error = null
        scope.launch {
            try {
                if (onSubmit(sent)) {
                    onConnected()
                } else {
                    busy = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = if (e is ApiError) e.message else "Something went wrong while connecting playback."
                busy = false
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) onClose() },
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 420.dp, max = 560.dp)
                .clip(dialogShape)
                .background(ConstellarrColors.Raised)
                .border(1.dp, ConstellarrColors.BorderStrong, dialogShape)
                .padding(ConstellarrSpace.Xl),
            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        ) {
            Text(
                text = "Connect playback to Jellyfin",
                style = ConstellarrType.MediaTitle,
            )
            Text(
                text = note,
                style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
            )

            val focusManager = LocalFocusManager.current
            @Suppress("DEPRECATION")
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Jellyfin password") },
                singleLine = true,
                enabled = !busy,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = ConstellarrColors.Foreground,
                    unfocusedTextColor = ConstellarrColors.Foreground,
                    focusedBorderColor = ConstellarrColors.Foreground,
                    unfocusedBorderColor = ConstellarrColors.BorderStrong,
                    focusedLabelColor = ConstellarrColors.Foreground,
                    unfocusedLabelColor = ConstellarrColors.MutedForeground,
                    cursorColor = ConstellarrColors.Signal,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(fieldFocus)
                    .tvDpadTextNavigation(focusManager),
            )

            if (!error.isNullOrBlank()) {
                Text(
                    text = error.orEmpty(),
                    style = ConstellarrType.Label.copy(color = ConstellarrColors.Destructive),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = ConstellarrSpace.Sm),
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvSecondaryButton(
                    label = "Close",
                    enabled = !busy,
                    onClick = onClose,
                )
                TvPrimaryButton(
                    label = "Connect",
                    busy = busy,
                    enabled = password.isNotEmpty() && !busy,
                    onClick = { submit() },
                )
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun PlayerMediaSessionEffect(
    context: Context,
    plan: PlaybackPlan,
    paused: Boolean,
    started: Boolean,
    failed: Boolean,
    waiting: Boolean,
    seekRevision: Int,
    positionProvider: () -> Double,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onFastForward: () -> Unit,
    onRewind: () -> Unit,
    onSeekTo: (Double) -> Unit,
    onStop: () -> Unit,
) {
    val latestPlay by rememberUpdatedState(onPlay)
    val latestPause by rememberUpdatedState(onPause)
    val latestFastForward by rememberUpdatedState(onFastForward)
    val latestRewind by rememberUpdatedState(onRewind)
    val latestSeekTo by rememberUpdatedState(onSeekTo)
    val latestStop by rememberUpdatedState(onStop)

    val mediaSession = remember(context, plan.playSessionId) {
        MediaSessionCompat(context, "ConstellarrTvPlayer")
    }

    DisposableEffect(mediaSession, plan.playSessionId) {
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, plan.title)
            .apply {
                if (!plan.subtitle.isNullOrBlank()) {
                    putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, plan.subtitle)
                }
                if (plan.durationSeconds > 0.0) {
                    putLong(MediaMetadataCompat.METADATA_KEY_DURATION, (plan.durationSeconds * 1000.0).roundToLong())
                }
            }
            .build()
        mediaSession.setMetadata(metadata)
        mediaSession.setCallback(
            object : MediaSessionCompat.Callback() {
                override fun onPlay() = latestPlay()
                override fun onPause() = latestPause()
                override fun onFastForward() = latestFastForward()
                override fun onRewind() = latestRewind()
                override fun onSeekTo(pos: Long) = latestSeekTo(pos / 1000.0)
                override fun onStop() = latestStop()
            },
        )
        mediaSession.isActive = true
        onDispose {
            mediaSession.isActive = false
            mediaSession.setCallback(null)
            mediaSession.release()
        }
    }

    // Push playback state only on transitions or seeks; Android extrapolates position from speed during steady playback.
    LaunchedEffect(mediaSession, paused, started, failed, waiting, seekRevision) {
        val stateCode = when {
            failed -> PlaybackStateCompat.STATE_ERROR
            waiting && !paused -> PlaybackStateCompat.STATE_BUFFERING
            paused -> PlaybackStateCompat.STATE_PAUSED
            started -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_BUFFERING
        }
        val state = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_REWIND or
                    PlaybackStateCompat.ACTION_FAST_FORWARD or
                    PlaybackStateCompat.ACTION_SEEK_TO or
                    PlaybackStateCompat.ACTION_STOP,
            )
            .setState(stateCode, max(0L, (positionProvider() * 1000.0).roundToLong()), if (paused) 0f else 1f)
            .build()
        mediaSession.setPlaybackState(state)
    }
}
