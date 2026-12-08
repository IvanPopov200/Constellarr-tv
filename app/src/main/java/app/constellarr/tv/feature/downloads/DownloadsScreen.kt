package app.constellarr.tv.feature.downloads

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.ApiErrorKind
import app.constellarr.tv.core.api.DownloadJob
import app.constellarr.tv.core.api.DownloadStorage
import app.constellarr.tv.core.api.DownloadsApi
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.api.TorrentJob
import app.constellarr.tv.core.api.TransferPolicy
import app.constellarr.tv.core.api.patchDownloadJobs
import app.constellarr.tv.core.api.patchTorrentJobs
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.ConstellarrImage
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.PosterFallbackCard
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.TvCallout
import app.constellarr.tv.core.ui.TvConfirmDialog
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.TvFilterChip
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvProgressBar
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.TvSectionHeader
import app.constellarr.tv.core.ui.TvSkeletonRows
import app.constellarr.tv.core.ui.TvStatusPill
import app.constellarr.tv.core.ui.formatBytes
import app.constellarr.tv.core.ui.formatSpeed
import app.constellarr.tv.core.ui.resolveArtwork
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private enum class DownloadsTab {
    Queue,
    Finished,
}

private data class PendingTransferConfirm(
    val transfer: Transfer,
    val action: TransferAction,
    val confirmation: TransferConfirmation,
)

private const val POLL_INTERVAL_MS = 5_000L

@Composable
fun DownloadsScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
) {
    val user = signedIn.user
    val hasReadAccess = user == null || user.permissions.contains(Permissions.DOWNLOADS_READ)
    if (!hasReadAccess) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(
                    horizontal = ConstellarrSpace.OverscanHorizontal,
                    vertical = ConstellarrSpace.OverscanVertical,
                ),
        ) {
            TvEmptyState(
                title = "You don't have access to downloads",
                message = "Ask an administrator to add downloads to your role.",
            )
        }
        return
    }

    val canWrite = user?.permissions?.contains(Permissions.DOWNLOADS_WRITE) == true
    val canReadSettings = user?.permissions?.contains(Permissions.SETTINGS_READ) == true
    val sseConnected by sessionManager.sseConnected.collectAsState()
    val scope = rememberCoroutineScope()

    var usenetJobs by remember(signedIn.connection) { mutableStateOf<List<DownloadJob>>(emptyList()) }
    var torrentJobs by remember(signedIn.connection) { mutableStateOf<List<TorrentJob>>(emptyList()) }
    var policy by remember(signedIn.connection) { mutableStateOf<TransferPolicy?>(null) }
    var storage by remember(signedIn.connection) { mutableStateOf<DownloadStorage?>(null) }

    var loading by remember(signedIn.connection) { mutableStateOf(true) }
    var loadError by remember(signedIn.connection) { mutableStateOf<String?>(null) }
    var forbidden by remember(signedIn.connection) { mutableStateOf(false) }
    var torrentsWarning by remember(signedIn.connection) { mutableStateOf<String?>(null) }

    var selectedTab by remember { mutableStateOf(DownloadsTab.Queue) }
    var selectedTransferKey by remember { mutableStateOf<String?>(null) }
    var pendingConfirm by remember { mutableStateOf<PendingTransferConfirm?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }

    var pendingQueuePause by remember { mutableStateOf<Boolean?>(null) }
    var queuePauseBusy by remember { mutableStateOf(false) }
    var queuePauseError by remember { mutableStateOf<String?>(null) }

    val reloadSignals = remember(signedIn.connection) { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }

    suspend fun fetchAll() {
        try {
            coroutineScope {
                val usenetDeferred = async { runCatching { DownloadsApi.listDownloads(signedIn.api) } }
                val torrentsDeferred = async { runCatching { DownloadsApi.listTorrents(signedIn.api) } }
                val policyDeferred = async { runCatching { DownloadsApi.getPolicy(signedIn.api) } }
                val storageDeferred = if (canReadSettings) {
                    async { runCatching { DownloadsApi.getStorage(signedIn.api) } }
                } else {
                    null
                }

                val usenetRes = usenetDeferred.await()
                val torrentsRes = torrentsDeferred.await()
                val policyRes = policyDeferred.await()
                val storageRes = storageDeferred?.await()

                val usenetErr = usenetRes.exceptionOrNull()
                if (usenetErr is CancellationException) throw usenetErr
                val torrentsErr = torrentsRes.exceptionOrNull()
                if (torrentsErr is CancellationException) throw torrentsErr

                if ((usenetErr as? ApiError)?.kind == ApiErrorKind.Forbidden) {
                    forbidden = true
                    loadError = null
                    loading = false
                    return@coroutineScope
                }

                forbidden = false
                if (usenetRes.isSuccess) {
                    usenetJobs = usenetRes.getOrThrow()
                    loadError = null
                } else {
                    loadError = usenetErr?.message ?: "Could not load downloads."
                }

                if (torrentsRes.isSuccess) {
                    torrentJobs = torrentsRes.getOrThrow()
                    torrentsWarning = null
                } else if (usenetRes.isSuccess) {
                    torrentsWarning = torrentsErr?.message ?: "Could not load torrents."
                }

                if (policyRes.isSuccess) {
                    policy = policyRes.getOrThrow()
                }
                if (storageRes != null && storageRes.isSuccess) {
                    storage = storageRes.getOrThrow()
                }
                loading = false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            loadError = e.message ?: "Could not load downloads."
            loading = false
        }
    }

    LaunchedEffect(signedIn.connection, canReadSettings) {
        fetchAll()
    }

    // Coalesce burst reload requests into sequential refreshes.
    LaunchedEffect(reloadSignals, canReadSettings) {
        reloadSignals.collect {
            fetchAll()
        }
    }

    LaunchedEffect(sessionManager, signedIn.connection) {
        sessionManager.events.collect { event ->
            when (event) {
                is ServerEvent.Progress -> {
                    val progress = event.transfer
                    val patched = when (progress.topic) {
                        "downloads", "usenet" -> {
                            val next = patchDownloadJobs(usenetJobs, progress)
                            if (next != null) {
                                usenetJobs = next
                                true
                            } else {
                                false
                            }
                        }
                        "torrents", "torrent" -> {
                            val next = patchTorrentJobs(torrentJobs, progress)
                            if (next != null) {
                                torrentJobs = next
                                true
                            } else {
                                false
                            }
                        }
                        else -> {
                            val nextDownloads = patchDownloadJobs(usenetJobs, progress)
                            if (nextDownloads != null) {
                                usenetJobs = nextDownloads
                                true
                            } else {
                                val nextTorrents = patchTorrentJobs(torrentJobs, progress)
                                if (nextTorrents != null) {
                                    torrentJobs = nextTorrents
                                    true
                                } else {
                                    false
                                }
                            }
                        }
                    }
                    if (!patched) {
                        reloadSignals.tryEmit(Unit)
                    }
                }
                is ServerEvent.TopicChanged -> {
                    if (event.topic == "downloads" || event.topic == "torrents") {
                        reloadSignals.tryEmit(Unit)
                    }
                }
                ServerEvent.Resync -> reloadSignals.tryEmit(Unit)
                ServerEvent.AccountChanged, ServerEvent.SignedOut -> Unit
            }
        }
    }

    // Poll every 5s only when SSE is disconnected.
    LaunchedEffect(signedIn.connection, sseConnected, canReadSettings) {
        if (sseConnected) return@LaunchedEffect
        while (isActive) {
            delay(POLL_INTERVAL_MS)
            fetchAll()
        }
    }

    val effective = policy?.effective
    val queue = remember(usenetJobs, torrentJobs, effective?.paused) {
        buildQueue(
            jobs = usenetJobs,
            torrents = torrentJobs,
            paused = effective?.paused == true,
        )
    }
    val totalSpeed = remember(queue.active) { queue.active.sumOf { it.bytesPerSecond } }
    val allTransfers = remember(queue) { queue.attention + queue.active + queue.finished }
    val selectedTransfer = remember(selectedTransferKey, allTransfers) {
        selectedTransferKey?.let { key -> allTransfers.firstOrNull { it.key == key } }
    }

    if (forbidden) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(
                    horizontal = ConstellarrSpace.OverscanHorizontal,
                    vertical = ConstellarrSpace.OverscanVertical,
                ),
        ) {
            TvEmptyState(
                title = "You don't have access to downloads",
                message = "Ask an administrator to add downloads to your role.",
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background),
        contentPadding = PaddingValues(
            horizontal = ConstellarrSpace.OverscanHorizontal,
            vertical = ConstellarrSpace.OverscanVertical,
        ),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
    ) {
        item(key = "header") {
            Text(
                text = "Downloads",
                style = ConstellarrType.PageTitle,
            )
        }

        if (loading) {
            item(key = "loading") {
                TvSkeletonRows(rowCount = 5)
            }
        } else if (loadError != null && allTransfers.isEmpty()) {
            item(key = "error") {
                TvErrorState(
                    title = "Could not load downloads",
                    message = loadError.orEmpty(),
                    onRetry = {
                        loading = true
                        scope.launch { fetchAll() }
                    },
                )
            }
        } else {
            if (!torrentsWarning.isNullOrBlank()) {
                item(key = "torrents-warning") {
                    TvCallout(
                        title = "Torrents could not be loaded",
                        message = torrentsWarning,
                        tone = StatusTone.Signal,
                    )
                }
            }

            if (effective?.paused == true) {
                item(key = "effective-paused") {
                    TvCallout(
                        title = if (effective.held) "Waiting for disk space" else "Transfers are paused",
                        message = effective.reason.ifBlank { null },
                        tone = StatusTone.Signal,
                    )
                }
            }

            item(key = "status-banner") {
                DownloadsStatusBanner(
                    configPaused = policy?.config?.paused == true,
                    effectivePaused = effective?.paused == true,
                    totalSpeed = totalSpeed,
                    activeCount = queue.active.size,
                    storage = storage,
                    canControlQueue = canWrite && policy != null,
                    queuePauseBusy = queuePauseBusy,
                    onToggleQueuePause = {
                        queuePauseError = null
                        pendingQueuePause = !(policy?.config?.paused == true)
                    },
                )
            }

            item(key = "tabs") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TvFilterChip(
                        label = "Queue",
                        selected = selectedTab == DownloadsTab.Queue,
                        count = queue.active.size + queue.attention.size,
                        onClick = { selectedTab = DownloadsTab.Queue },
                    )
                    TvFilterChip(
                        label = "Finished",
                        selected = selectedTab == DownloadsTab.Finished,
                        count = queue.finished.size,
                        onClick = { selectedTab = DownloadsTab.Finished },
                    )
                }
            }

            if (selectedTab == DownloadsTab.Queue) {
                if (queue.attention.isEmpty() && queue.active.isEmpty()) {
                    item(key = "queue-empty") {
                        TvEmptyState(
                            title = "Nothing downloading",
                            message = "Releases grabbed for a movie, series, or album appear here with live progress.",
                        )
                    }
                } else {
                    if (queue.attention.isNotEmpty()) {
                        item(key = "attention-header") {
                            TvSectionHeader(title = "Needs attention")
                        }
                        items(items = queue.attention, key = { it.key }) { transfer ->
                            TransferCard(
                                transfer = transfer,
                                signedIn = signedIn,
                                onClick = {
                                    actionError = null
                                    selectedTransferKey = transfer.key
                                },
                            )
                        }
                    }

                    if (queue.active.isNotEmpty()) {
                        if (queue.attention.isNotEmpty()) {
                            item(key = "active-header") {
                                TvSectionHeader(title = "In progress")
                            }
                        }
                        items(items = queue.active, key = { it.key }) { transfer ->
                            TransferCard(
                                transfer = transfer,
                                signedIn = signedIn,
                                onClick = {
                                    actionError = null
                                    selectedTransferKey = transfer.key
                                },
                            )
                        }
                    }
                }
            } else {
                if (queue.finished.isEmpty()) {
                    item(key = "finished-empty") {
                        TvEmptyState(
                            title = "Nothing finished yet",
                            message = "Completed and cancelled transfers appear here.",
                        )
                    }
                } else {
                    items(items = queue.finished, key = { it.key }) { transfer ->
                        TransferCard(
                            transfer = transfer,
                            signedIn = signedIn,
                            onClick = {
                                actionError = null
                                selectedTransferKey = transfer.key
                            },
                        )
                    }
                    if (queue.finished.size >= DownloadsApi.HISTORY_LIMIT) {
                        item(key = "history-cap") {
                            Text(
                                text = "Showing the latest ${DownloadsApi.HISTORY_LIMIT} finished transfers.",
                                style = ConstellarrType.Caption.copy(color = ConstellarrColors.FaintForeground),
                            )
                        }
                    }
                }
            }
        }
    }

    // Queue-wide pause/resume confirmation dialog.
    val pauseTarget = pendingQueuePause
    if (pauseTarget != null) {
        val confirmSpec = queuePauseConfirmation(pausing = pauseTarget)
        TvConfirmDialog(
            title = confirmSpec.title,
            message = confirmSpec.message,
            confirmLabel = confirmSpec.confirmLabel,
            destructive = confirmSpec.destructive,
            busy = queuePauseBusy,
            error = queuePauseError,
            onConfirm = {
                scope.launch {
                    queuePauseBusy = true
                    queuePauseError = null
                    try {
                        policy = if (pauseTarget) {
                            DownloadsApi.pauseAll(signedIn.api)
                        } else {
                            DownloadsApi.resumeAll(signedIn.api)
                        }
                        pendingQueuePause = null
                        reloadSignals.tryEmit(Unit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        queuePauseError = e.message ?: "Could not update queue state."
                    } finally {
                        queuePauseBusy = false
                    }
                }
            },
            onDismiss = {
                if (!queuePauseBusy) {
                    pendingQueuePause = null
                    queuePauseError = null
                }
            },
        )
    }

    // Transfer actions dialog.
    val activeDialogTransfer = selectedTransfer
    if (activeDialogTransfer != null && pendingConfirm == null) {
        TransferActionsDialog(
            transfer = activeDialogTransfer,
            canWrite = canWrite,
            busy = actionBusy,
            error = actionError,
            onOpenInLibrary = {
                val link = activeDialogTransfer.link
                selectedTransferKey = null
                if (link != null && link.libraryId.isNotBlank()) {
                    when (link.mediaType) {
                        "movie" -> onOpenMovie(link.libraryId)
                        "tv", "series" -> onOpenSeries(link.libraryId)
                    }
                }
            },
            onSelectAction = { action ->
                val confirmSpec = transferActionConfirmation(activeDialogTransfer, action)
                if (confirmSpec != null) {
                    actionError = null
                    pendingConfirm = PendingTransferConfirm(activeDialogTransfer, action, confirmSpec)
                } else {
                    scope.launch {
                        actionBusy = true
                        actionError = null
                        try {
                            executeTransferAction(signedIn.api, activeDialogTransfer, action)
                            selectedTransferKey = null
                            reloadSignals.tryEmit(Unit)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            actionError = e.message ?: "${transferActionLabel(action)} failed."
                        } finally {
                            actionBusy = false
                        }
                    }
                }
            },
            onDismiss = {
                if (!actionBusy) {
                    selectedTransferKey = null
                    actionError = null
                }
            },
        )
    }

    // Consequential transfer action confirmation dialog.
    val confirmAction = pendingConfirm
    if (confirmAction != null) {
        TvConfirmDialog(
            title = confirmAction.confirmation.title,
            message = confirmAction.confirmation.message,
            confirmLabel = confirmAction.confirmation.confirmLabel,
            destructive = confirmAction.confirmation.destructive,
            busy = actionBusy,
            error = actionError,
            onConfirm = {
                scope.launch {
                    actionBusy = true
                    actionError = null
                    try {
                        executeTransferAction(signedIn.api, confirmAction.transfer, confirmAction.action)
                        pendingConfirm = null
                        selectedTransferKey = null
                        reloadSignals.tryEmit(Unit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        actionError = e.message ?: "${transferActionLabel(confirmAction.action)} failed."
                    } finally {
                        actionBusy = false
                    }
                }
            },
            onDismiss = {
                if (!actionBusy) {
                    pendingConfirm = null
                    actionError = null
                }
            },
        )
    }
}

@Composable
private fun DownloadsStatusBanner(
    configPaused: Boolean,
    effectivePaused: Boolean,
    totalSpeed: Long,
    activeCount: Int,
    storage: DownloadStorage?,
    canControlQueue: Boolean,
    queuePauseBusy: Boolean,
    onToggleQueuePause: () -> Unit,
) {
    val shape = RoundedCornerShape(ConstellarrRadius.Xl)
    val paused = configPaused || effectivePaused
    val headline = when {
        paused -> "Paused"
        totalSpeed > 0L -> formatSpeed(totalSpeed.toDouble())
        else -> "Idle"
    }
    val detail = when {
        paused -> "Usenet and torrents wait until you resume"
        activeCount > 0 -> "$activeCount active ${if (activeCount == 1) "transfer" else "transfers"}"
        else -> "Nothing is moving right now"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ConstellarrColors.Card)
            .border(1.dp, ConstellarrColors.BorderStrong, shape)
            .padding(ConstellarrSpace.Lg),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = headline,
                    style = ConstellarrType.MediaTitle.copy(
                        color = if (paused) ConstellarrColors.Signal else ConstellarrColors.Foreground,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                )
                Text(
                    text = detail,
                    style = ConstellarrType.Label.copy(
                        color = ConstellarrColors.MutedForeground,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (canControlQueue) {
                Spacer(modifier = Modifier.width(ConstellarrSpace.Lg))
                if (configPaused) {
                    TvPrimaryButton(
                        label = "Resume all",
                        icon = Icons.Rounded.PlayArrow,
                        busy = queuePauseBusy,
                        onClick = onToggleQueuePause,
                    )
                } else {
                    TvSecondaryButton(
                        label = "Pause all",
                        icon = Icons.Rounded.Pause,
                        busy = queuePauseBusy,
                        onClick = onToggleQueuePause,
                    )
                }
            }
        }

        if (storage != null && storage.totalBytes > 0L) {
            val usedPercent = (((storage.totalBytes - storage.freeBytes).toDouble() / storage.totalBytes.toDouble()) * 100.0)
                .coerceIn(0.0, 100.0)
                .toFloat()
            val tight = if (storage.reserveBytes > 0L) {
                storage.freeBytes <= (storage.reserveBytes * 1.5).toLong()
            } else {
                usedPercent > 90f
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = storageLine(storage),
                        style = ConstellarrType.Figures,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(ConstellarrSpace.Md))
                    Text(
                        text = "${usedPercent.roundToInt()}% used",
                        style = ConstellarrType.Caption.copy(
                            color = if (tight) ConstellarrColors.Signal else ConstellarrColors.FaintForeground,
                            fontFeatureSettings = "tnum",
                        ),
                        maxLines = 1,
                    )
                }
                TvProgressBar(
                    percent = usedPercent,
                    active = tight,
                )
            }
        }
    }
}

@Composable
private fun TransferCard(
    transfer: Transfer,
    signedIn: SessionState.SignedIn,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(ConstellarrRadius.Xl)
    val isAttention = transfer.group == TransferGroup.Attention
    val restBorderColor = if (isAttention) {
        ConstellarrColors.Destructive.copy(alpha = 0.45f)
    } else {
        ConstellarrColors.Border
    }

    val figures = liveFigures(transfer)
    val sizeText = if (transfer.bytesTotal > 0L) formatBytes(transfer.bytesTotal) else ""
    val rightMeta = figures.ifEmpty { sizeText }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.Card,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Raised,
            focusedContentColor = ConstellarrColors.Foreground,
            pressedContainerColor = ConstellarrColors.Secondary,
            pressedContentColor = ConstellarrColors.Foreground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f, pressedScale = 0.99f),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, restBorderColor), shape = shape),
            focusedBorder = Border(
                border = BorderStroke(2.dp, ConstellarrColors.Foreground),
                shape = shape,
            ),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ConstellarrSpace.Lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
        ) {
            TransferLeadingArt(transfer = transfer, signedIn = signedIn)

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = transfer.title,
                    style = ConstellarrType.Section,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                if (transfer.link != null && transfer.release.isNotBlank() && transfer.release != transfer.title) {
                    Text(
                        text = transfer.release,
                        style = ConstellarrType.Caption.copy(color = ConstellarrColors.FaintForeground),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (transfer.percent != null) {
                    TvProgressBar(
                        percent = transfer.percent,
                        active = transfer.status.live,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TvStatusPill(
                        status = transfer.status,
                        wrap = isAttention,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (rightMeta.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(ConstellarrSpace.Md))
                        Text(
                            text = rightMeta,
                            style = ConstellarrType.Figures,
                            maxLines = 1,
                        )
                    }
                }

                if (isAttention && !transfer.error.isNullOrBlank()) {
                    Text(
                        text = transfer.error,
                        style = ConstellarrType.Caption.copy(color = ConstellarrColors.Destructive),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferLeadingArt(
    transfer: Transfer,
    signedIn: SessionState.SignedIn,
) {
    val thumbShape = RoundedCornerShape(ConstellarrRadius.Md)
    val link = transfer.link
    if (link != null) {
        val kind = when (link.mediaType) {
            "movie" -> MediaKind.Movie
            "music" -> MediaKind.Music
            else -> MediaKind.Tv
        }
        val artwork = remember(signedIn.connection, link.poster) {
            resolveArtwork(
                serverUrl = signedIn.connection.serverUrl,
                token = signedIn.connection.token,
                src = link.poster,
                pixelWidth = 128,
            )
        }
        Box(
            modifier = Modifier
                .width(46.dp)
                .height(68.dp)
                .clip(thumbShape)
                .border(1.dp, ConstellarrColors.BorderStrong, thumbShape),
        ) {
            ConstellarrImage(
                request = artwork,
                contentDescription = transfer.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                placeholder = { PosterFallbackCard(title = link.title, kind = kind, compact = true) },
                error = { PosterFallbackCard(title = link.title, kind = kind, compact = true) },
            )
        }
    } else {
        val icon = when (transfer.protocol) {
            TransferProtocol.Usenet -> Icons.Rounded.CloudDownload
            TransferProtocol.Torrent -> Icons.Rounded.SwapVert
        }
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(thumbShape)
                .background(ConstellarrColors.Raised)
                .border(1.dp, ConstellarrColors.Border, thumbShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = transfer.protocol.name,
                tint = ConstellarrColors.MutedForeground,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun TransferActionsDialog(
    transfer: Transfer,
    canWrite: Boolean,
    busy: Boolean,
    error: String?,
    onOpenInLibrary: () -> Unit,
    onSelectAction: (TransferAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val firstButtonFocus = remember { FocusRequester() }
    val dialogShape = RoundedCornerShape(ConstellarrRadius.Xl)
    val canOpenLibrary = transfer.link?.let { link ->
        link.libraryId.isNotBlank() && (link.mediaType == "movie" || link.mediaType == "tv" || link.mediaType == "series")
    } == true
    val actions = if (canWrite) transfer.actions else emptyList()

    LaunchedEffect(transfer.key) {
        firstButtonFocus.requestFocus()
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvStatusPill(status = transfer.status)
                Text(
                    text = if (transfer.protocol == TransferProtocol.Usenet) "Usenet" else "Torrent",
                    style = ConstellarrType.Caption.copy(color = ConstellarrColors.FaintForeground),
                )
            }

            Text(
                text = transfer.title,
                style = ConstellarrType.MediaTitle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (transfer.release.isNotBlank() && transfer.release != transfer.title) {
                Text(
                    text = transfer.release,
                    style = ConstellarrType.Caption.copy(color = ConstellarrColors.MutedForeground),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val stats = buildList {
                if (transfer.bytesTotal > 0L) {
                    add("${formatBytes(transfer.bytesDone)} / ${formatBytes(transfer.bytesTotal)}")
                }
                val live = liveFigures(transfer)
                if (live.isNotEmpty()) add(live)
            }.joinToString(" · ")
            if (stats.isNotEmpty()) {
                Text(
                    text = stats,
                    style = ConstellarrType.Figures,
                )
            }

            if (!transfer.error.isNullOrBlank()) {
                Text(
                    text = transfer.error,
                    style = ConstellarrType.Label.copy(color = ConstellarrColors.Destructive),
                )
            }

            if (!error.isNullOrBlank()) {
                Text(
                    text = error,
                    style = ConstellarrType.Label.copy(color = ConstellarrColors.Destructive),
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            ) {
                var focusAssigned = false
                if (canOpenLibrary) {
                    focusAssigned = true
                    TvPrimaryButton(
                        label = "Open in library",
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        enabled = !busy,
                        onClick = onOpenInLibrary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(firstButtonFocus),
                    )
                }

                actions.forEach { action ->
                    val destructive = action == TransferAction.Cancel ||
                        action == TransferAction.Remove ||
                        action == TransferAction.Delete
                    val buttonModifier = if (!focusAssigned) {
                        focusAssigned = true
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(firstButtonFocus)
                    } else {
                        Modifier.fillMaxWidth()
                    }
                    TvSecondaryButton(
                        label = transferActionLabel(action),
                        destructive = destructive,
                        busy = busy,
                        enabled = !busy,
                        onClick = { onSelectAction(action) },
                        modifier = buttonModifier,
                    )
                }

                val closeModifier = if (!focusAssigned) {
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(firstButtonFocus)
                } else {
                    Modifier.fillMaxWidth()
                }
                TvSecondaryButton(
                    label = "Close",
                    enabled = !busy,
                    onClick = onDismiss,
                    modifier = closeModifier,
                )
            }
        }
    }
}
