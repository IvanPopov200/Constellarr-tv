package app.constellarr.tv.feature.explore

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.DiscoveryApi
import app.constellarr.tv.core.api.MediaRequest
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.RequestFilter
import app.constellarr.tv.core.api.RequestsApi
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.ArtworkRequest
import app.constellarr.tv.core.ui.ConstellarrImage
import app.constellarr.tv.core.ui.PosterFallbackCard
import app.constellarr.tv.core.ui.ProvideTvVerticalBringIntoViewSpec
import app.constellarr.tv.core.ui.TvConfirmDialog
import app.constellarr.tv.core.ui.TvEmptyState
import app.constellarr.tv.core.ui.TvErrorState
import app.constellarr.tv.core.ui.Marquee
import app.constellarr.tv.core.ui.TvFilterChip
import app.constellarr.tv.core.ui.TvFocusRow
import app.constellarr.tv.core.ui.TvPrimaryButton
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.TvSkeletonRows
import app.constellarr.tv.core.ui.TvStatusPill
import app.constellarr.tv.core.ui.formatRelativeOrDate
import app.constellarr.tv.core.ui.resolveArtwork
import app.constellarr.tv.core.ui.tvDpadTextNavigation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface RequestPendingConfirm {
    data class Approve(val request: MediaRequest, val manual: Boolean) : RequestPendingConfirm
    data class Cancel(val request: MediaRequest) : RequestPendingConfirm
}

@Composable
fun RequestsScreen(
    signedIn: SessionState.SignedIn,
    sessionManager: SessionManager,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
    onBack: () -> Unit,
) {
    val canRead = signedIn.hasPermission(Permissions.REQUESTS_READ)
    val canApprove = signedIn.hasPermission(Permissions.REQUESTS_APPROVE)
    val currentUserId = signedIn.user?.id

    if (!canRead) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ConstellarrColors.Background)
                .padding(
                    horizontal = ConstellarrSpace.OverscanHorizontal,
                    vertical = ConstellarrSpace.OverscanVertical,
                ),
            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
        ) {
            TvSecondaryButton(
                label = "Back",
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack,
            )
            TvEmptyState(
                title = "Requests are not available for this account",
                message = "Your account does not have permission to view media requests.",
            )
        }
        return
    }

    val scope = rememberCoroutineScope()
    var requests by remember(signedIn.connection) { mutableStateOf<List<MediaRequest>>(emptyList()) }
    var loaded by remember(signedIn.connection) { mutableStateOf(false) }
    var loading by remember(signedIn.connection) { mutableStateOf(true) }
    var error by remember(signedIn.connection) { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var selectedTab by remember { mutableStateOf(RequestFilterTab.All) }

    var activeRequest by remember { mutableStateOf<MediaRequest?>(null) }
    var pendingConfirm by remember { mutableStateOf<RequestPendingConfirm?>(null) }
    var approvalNotice by remember { mutableStateOf<String?>(null) }
    var sheetBusy by remember { mutableStateOf(false) }
    var sheetError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(signedIn.connection, reloadTick) {
        if (!loaded) loading = true
        try {
            val response = RequestsApi.listRequests(signedIn.api, RequestFilter(limit = 200))
            requests = response.requests
            loaded = true
            error = null
            activeRequest = activeRequest?.let { open ->
                response.requests.firstOrNull { it.id == open.id }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!loaded) error = describeApiError(e)
        } finally {
            loading = false
        }
    }

    val sseConnected by sessionManager.sseConnected.collectAsState()
    LaunchedEffect(signedIn.connection, sessionManager) {
        sessionManager.events.collect { event ->
            if (shouldRefreshExplore(event)) {
                reloadTick++
            }
        }
    }

    LaunchedEffect(signedIn.connection, sseConnected) {
        if (sseConnected) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(15_000L)
            reloadTick++
        }
    }

    val filteredRequests = remember(requests, selectedTab) { filterRequests(requests, selectedTab) }
    val tabCounts = remember(requests) {
        RequestFilterTab.entries.associateWith { tab -> filterRequests(requests, tab).size }
    }
    val serverUrl = signedIn.connection.serverUrl
    val token = signedIn.connection.token

    val listState = rememberLazyListState()
    val pinnedTopKeys = remember { setOf<Any>("requests-header", "requests-filters") }

    ProvideTvVerticalBringIntoViewSpec(
        listState = listState,
        pinnedTopKeys = pinnedTopKeys,
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background),
        contentPadding = PaddingValues(
            horizontal = Marquee.Edge,
            vertical = ConstellarrSpace.OverscanVertical + 8.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
    ) {
        item(key = "requests-header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Back on the remote returns to Discover; there is no on-screen Back button.
                    Text(
                        text = "Requests",
                        style = Marquee.HeroTitle.copy(fontSize = 28.sp, lineHeight = 32.sp),
                    )
                }

                TvSecondaryButton(
                    label = "Refresh",
                    icon = Icons.Rounded.Refresh,
                    onClick = { reloadTick++ },
                )
            }
        }

        approvalNotice?.let { notice ->
            item(key = "approval-notice") { Text(notice, style = ConstellarrType.Body) }
        }
        item(key = "requests-filters") {
            TvFocusRow(
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                verticalAlignment = Alignment.CenterVertically,
            ) { firstTabFocus ->
                RequestFilterTab.entries.forEachIndexed { index, tab ->
                    val count = if (loaded) tabCounts[tab] else null
                    TvFilterChip(
                        label = tab.label,
                        selected = selectedTab == tab,
                        count = count,
                        onClick = { selectedTab = tab },
                        modifier = if (index == 0) Modifier.focusRequester(firstTabFocus) else Modifier,
                    )
                }
            }
        }

        when {
            loading && !loaded -> {
                item(key = "requests-loading") {
                    TvSkeletonRows(rowCount = 5)
                }
            }

            error != null && !loaded -> {
                item(key = "requests-error") {
                    TvErrorState(
                        title = "Could not load requests",
                        message = error!!,
                        onRetry = {
                            error = null
                            reloadTick++
                        },
                    )
                }
            }

            filteredRequests.isEmpty() -> {
                item(key = "requests-empty") {
                    val emptyTitle = when (selectedTab) {
                        RequestFilterTab.All -> "No requests yet"
                        RequestFilterTab.Pending -> "Nothing waiting for review"
                        else -> "No ${selectedTab.label.lowercase()} requests"
                    }
                    val emptyMsg = when (selectedTab) {
                        RequestFilterTab.All, RequestFilterTab.Pending ->
                            "Title requests appear here when people ask to add movies or TV series."
                        else -> "Switch filters to see requests in other states."
                    }
                    TvEmptyState(title = emptyTitle, message = emptyMsg)
                }
            }

            else -> {
                items(
                    items = filteredRequests,
                    key = { "${selectedTab.name}:${it.id}" },
                    contentType = { "request" },
                ) { request ->
                    RequestListItem(
                        request = request,
                        artwork = resolveArtwork(serverUrl, token, request.poster, 180),
                        canApprove = canApprove,
                        currentUserId = currentUserId,
                        onClick = {
                            sheetError = null
                            activeRequest = request
                        },
                    )
                }
            }
        }
    }
    }

    activeRequest?.let { selected ->
        if (pendingConfirm == null) {
            RequestActionDialog(
                request = selected,
                client = signedIn.api,
                canApprove = canApprove,
                currentUserId = currentUserId,
                busy = sheetBusy,
                error = sheetError,
                onDismiss = {
                    if (!sheetBusy) {
                        sheetError = null
                        activeRequest = null
                    }
                },
                onOpenInLibrary = {
                    activeRequest = null
                    if (selected.mediaType == "movie") {
                        onOpenMovie(selected.libraryId)
                    } else {
                        onOpenSeries(selected.libraryId)
                    }
                },
                onOpenTitlePage = {
                    if (sheetBusy || selected.providerId.isBlank()) return@RequestActionDialog
                    sheetBusy = true
                    sheetError = null
                    scope.launch {
                        try {
                            val type = if (selected.mediaType == "tv") "tv" else "movie"
                            val view = DiscoveryApi.getTitleByImdb(signedIn.api, type, selected.providerId)
                            activeRequest = null
                            val libId = view.card.libraryId?.takeIf { it.isNotBlank() }
                            if (libId != null) {
                                if (type == "movie") onOpenMovie(libId) else onOpenSeries(libId)
                            } else {
                                val targetTmdbId = view.tmdbId.takeIf { it > 0 } ?: view.card.tmdbId
                                onOpenExploreTitle(type, targetTmdbId)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            sheetError = describeApiError(e)
                        } finally {
                            sheetBusy = false
                        }
                    }
                },
                allowManual = signedIn.hasPermission(Permissions.LIBRARY_WRITE) && signedIn.hasPermission(Permissions.LIBRARY_READ),
                onRequestApprove = { manual ->
                    sheetError = null
                    pendingConfirm = RequestPendingConfirm.Approve(selected, manual)
                },
                onDecline = { reason ->
                    if (sheetBusy) return@RequestActionDialog
                    sheetBusy = true
                    sheetError = null
                    scope.launch {
                        try {
                            RequestsApi.rejectRequest(signedIn.api, selected.id, reason)
                            activeRequest = null
                            reloadTick++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            sheetError = describeApiError(e)
                        } finally {
                            sheetBusy = false
                        }
                    }
                },
                onRequestCancel = {
                    sheetError = null
                    pendingConfirm = RequestPendingConfirm.Cancel(selected)
                },
            )
        }
    }

    when (val confirm = pendingConfirm) {
        is RequestPendingConfirm.Approve -> {
            val req = confirm.request
            TvConfirmDialog(
                title = "Approve ${req.title}${req.seasonSuffix()}?",
                message = when {
                    req.delivery.approval?.manual == true -> "Resume with manual release selection. No automatic download."
                    confirm.manual -> "Approve with server defaults and leave release selection to you. No automatic download."
                    else -> "Approve with server defaults. Constellarr will search and may start downloading."
                },
                confirmLabel = "Approve",
                busy = sheetBusy,
                error = sheetError,
                onDismiss = {
                    sheetError = null
                    pendingConfirm = null
                },
                onConfirm = {
                    if (sheetBusy) return@TvConfirmDialog
                    sheetBusy = true
                    sheetError = null
                    scope.launch {
                        try {
                            val approved = RequestsApi.approveRequest(
                                client = signedIn.api,
                                described = req,
                                manual = confirm.manual,
                            )
                            val deferred = approved.deferredSeasons
                            approvalNotice = if (deferred.isEmpty()) null else
                                "Approved ${approved.title}. Waiting for season information: ${deferred.joinToString()}."
                            if (confirm.manual && deferred.isEmpty() && signedIn.hasPermission(Permissions.LIBRARY_READ) &&
                                signedIn.hasPermission(Permissions.LIBRARY_WRITE) && approved.libraryId.isNotBlank()
                            ) {
                                if (approved.mediaType == "movie") onOpenMovie(approved.libraryId)
                                else if (approved.mediaType == "tv") onOpenSeries(approved.libraryId)
                            }
                            pendingConfirm = null
                            activeRequest = null
                            reloadTick++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            sheetError = describeApiError(e)
                            if (e is ApiError && e.status == 409) reloadTick++
                        } finally {
                            sheetBusy = false
                        }
                    }
                },
            )
        }

        is RequestPendingConfirm.Cancel -> {
            val req = confirm.request
            TvConfirmDialog(
                title = "Cancel request for ${req.title}?",
                message = "Your pending request will be cancelled and removed from the review queue.",
                confirmLabel = "Cancel request",
                destructive = true,
                busy = sheetBusy,
                error = sheetError,
                onDismiss = {
                    sheetError = null
                    pendingConfirm = null
                },
                onConfirm = {
                    if (sheetBusy) return@TvConfirmDialog
                    sheetBusy = true
                    sheetError = null
                    scope.launch {
                        try {
                            RequestsApi.cancelRequest(signedIn.api, req.id)
                            pendingConfirm = null
                            activeRequest = null
                            reloadTick++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            sheetError = describeApiError(e)
                            if (e is ApiError && e.status == 409) reloadTick++
                        } finally {
                            sheetBusy = false
                        }
                    }
                },
            )
        }

        null -> Unit
    }
}

@Composable
private fun RequestListItem(
    request: MediaRequest,
    artwork: ArtworkRequest?,
    canApprove: Boolean,
    currentUserId: String?,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(ConstellarrRadius.Lg)
    val posterShape = RoundedCornerShape(ConstellarrRadius.Md)
    val state = resolveRequestState(request, canApprove = canApprove)
    val titleText = if (request.year > 0) "${request.title} (${request.year})" else request.title
    val metaParts = buildList {
        add(request.mediaLabel())
        if (canApprove) {
            add("Requested by ${requesterDisplayName(request, currentUserId)}")
        }
        val relTime = formatRelativeOrDate(request.createdAt)
        if (relTime != "—") add(relTime)
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.Card,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Raised,
            focusedContentColor = ConstellarrColors.Foreground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f, pressedScale = 0.99f),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, ConstellarrColors.Border), shape = shape),
            focusedBorder = Border(border = BorderStroke(2.dp, ConstellarrColors.Foreground), shape = shape),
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
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .height(72.dp)
                    .clip(posterShape)
                    .border(1.dp, ConstellarrColors.Border, posterShape),
            ) {
                ConstellarrImage(
                    request = artwork,
                    contentDescription = request.title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    crossfadeMillis = 0,
                    error = {
                        PosterFallbackCard(
                            title = request.title,
                            kind = cardMediaKind(request.mediaType),
                            compact = true,
                        )
                    },
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = titleText,
                    style = ConstellarrType.Section.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = metaParts.joinToString(" · "),
                    style = ConstellarrType.Label.copy(color = ConstellarrColors.MutedForeground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!state.detail.isNullOrBlank()) {
                    Text(
                        text = state.detail,
                        style = ConstellarrType.Caption.copy(color = ConstellarrColors.FaintForeground),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            TvStatusPill(status = state.status)
        }
    }
}

@Composable
private fun RequestActionDialog(
    client: ApiClient,
    request: MediaRequest,
    canApprove: Boolean,
    currentUserId: String?,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onOpenInLibrary: () -> Unit,
    onOpenTitlePage: () -> Unit,
    allowManual: Boolean,
    onRequestApprove: (Boolean) -> Unit,
    onDecline: (String) -> Unit,
    onRequestCancel: () -> Unit,
) {
    val dialogShape = RoundedCornerShape(ConstellarrRadius.Xl)
    val initialFocus = remember { FocusRequester() }
    var declining by remember(request.id) { mutableStateOf(false) }
    var declineReason by remember(request.id) { mutableStateOf("") }

    val state = resolveRequestState(request, canApprove = canApprove)
    val inLibrary = canOpenRequestInLibrary(request)
    val canOpenTitle = !inLibrary &&
        request.providerId.isNotBlank() &&
        (request.mediaType == "movie" || request.mediaType == "tv")
    val showApprove = canApprove && (request.status == "pending" || request.status == "approving")
    val savedManual = request.delivery.approval?.manual == true
    var history by remember(request.id) { mutableStateOf("") }
    LaunchedEffect(client, request.id, request.updatedAt) {
        history = try {
            val detail = RequestsApi.getRequest(client, request.id)
            detail.events.sortedByDescending { it.createdAt }.take(3).joinToString("\n") {
                listOf(it.actorName, it.action.replace('_', ' '), it.message, formatRelativeOrDate(it.createdAt))
                    .filter(String::isNotBlank).joinToString(" · ")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "Request history is unavailable."
        }
    }
    val showDecline = canApprove && request.status == "pending"
    val showCancel = !currentUserId.isNullOrBlank() &&
        request.userId == currentUserId &&
        request.status == "pending"

    LaunchedEffect(request.id) {
        initialFocus.requestFocus()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy,
        ),
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 420.dp, max = 560.dp)
                .verticalScroll(rememberScrollState())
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
                Text(
                    text = if (request.year > 0) "${request.title} (${request.year})" else request.title,
                    style = ConstellarrType.MediaTitle,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                TvStatusPill(status = state.status)
            }

            val meta = buildList {
                add(request.mediaLabel())
                if (canApprove) add("Requested by ${requesterDisplayName(request, currentUserId)}")
                val rel = formatRelativeOrDate(request.createdAt)
                if (rel != "—") add(rel)
            }.joinToString(" · ")
            Text(
                text = meta,
                style = ConstellarrType.Label.copy(color = ConstellarrColors.MutedForeground),
            )

            if (!state.detail.isNullOrBlank()) {
                Text(
                    text = state.detail,
                    style = ConstellarrType.Body.copy(color = ConstellarrColors.Foreground.copy(alpha = 0.85f)),
                )
            }

            if (request.message.isNotBlank()) Text(request.message, style = ConstellarrType.Body, maxLines = 3)
            if (history.isNotBlank()) Text(history, style = ConstellarrType.Label, maxLines = 5)
            if (!error.isNullOrBlank()) {
                Text(
                    text = error,
                    style = ConstellarrType.Label.copy(color = ConstellarrColors.Destructive),
                )
            }

            if (declining) {
                val focusManager = LocalFocusManager.current
                OutlinedTextField(
                    value = declineReason,
                    onValueChange = { declineReason = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvDpadTextNavigation(focusManager),
                    singleLine = true,
                    label = {
                        Text(
                            text = "Reason for declining (required)",
                            style = ConstellarrType.Caption.copy(color = ConstellarrColors.MutedForeground),
                        )
                    },
                    textStyle = ConstellarrType.Body.copy(color = ConstellarrColors.Foreground),
                    shape = RoundedCornerShape(ConstellarrRadius.Md),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = ConstellarrColors.Card,
                        unfocusedContainerColor = ConstellarrColors.Card,
                        focusedBorderColor = ConstellarrColors.Foreground,
                        unfocusedBorderColor = ConstellarrColors.Border,
                        cursorColor = ConstellarrColors.Foreground,
                        focusedTextColor = ConstellarrColors.Foreground,
                        unfocusedTextColor = ConstellarrColors.Foreground,
                    ),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md, Alignment.End),
                ) {
                    TvSecondaryButton(
                        label = "Back",
                        enabled = !busy,
                        onClick = { declining = false },
                    )
                    TvSecondaryButton(
                        label = "Confirm decline",
                        icon = Icons.Rounded.Close,
                        destructive = true,
                        busy = busy,
                        enabled = !busy && declineReason.isNotBlank(),
                        onClick = { onDecline(declineReason) },
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                ) {
                    var focusAssigned = false
                    fun nextFocusModifier(): Modifier = if (!focusAssigned) {
                        focusAssigned = true
                        Modifier.focusRequester(initialFocus)
                    } else {
                        Modifier
                    }

                    if (inLibrary) {
                        TvPrimaryButton(
                            label = "Open in library",
                            icon = Icons.AutoMirrored.Rounded.OpenInNew,
                            enabled = !busy,
                            onClick = onOpenInLibrary,
                            modifier = nextFocusModifier().fillMaxWidth(),
                        )
                    } else if (canOpenTitle) {
                        TvPrimaryButton(
                            label = "Open title page",
                            icon = Icons.AutoMirrored.Rounded.OpenInNew,
                            busy = busy,
                            enabled = !busy,
                            onClick = onOpenTitlePage,
                            modifier = nextFocusModifier().fillMaxWidth(),
                        )
                    }

                    if (showApprove) {
                        TvPrimaryButton(
                            label = if (savedManual) "Resume manual approval" else "Approve",
                            icon = Icons.Rounded.Check,
                            enabled = !busy,
                            onClick = { onRequestApprove(savedManual) },
                            modifier = nextFocusModifier().fillMaxWidth(),
                        )
                    }

                    if (showApprove && request.status == "pending" && !savedManual && allowManual && request.mediaType in listOf("movie", "tv")) {
                        TvSecondaryButton(
                            label = "Approve and choose release",
                            enabled = !busy,
                            onClick = { onRequestApprove(true) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (showDecline) {
                        TvSecondaryButton(
                            label = "Decline",
                            icon = Icons.Rounded.Close,
                            destructive = true,
                            enabled = !busy,
                            onClick = { declining = true },
                            modifier = nextFocusModifier().fillMaxWidth(),
                        )
                    }

                    if (showCancel) {
                        TvSecondaryButton(
                            label = "Cancel request",
                            icon = Icons.Rounded.Close,
                            destructive = true,
                            enabled = !busy,
                            onClick = onRequestCancel,
                            modifier = nextFocusModifier().fillMaxWidth(),
                        )
                    }

                    TvSecondaryButton(
                        label = "Close",
                        enabled = !busy,
                        onClick = onDismiss,
                        modifier = nextFocusModifier().fillMaxWidth(),
                    )
                }
            }
        }
    }
}

internal fun MediaRequest.seasonSuffix() = when {
    mediaType != "tv" -> ""
    seasons.isEmpty() -> " · All seasons"
    else -> " · Seasons ${seasons.joinToString()}"
}

private fun MediaRequest.mediaLabel() = when (mediaType) {
    "tv" -> "Series" + seasonSuffix()
    "music" -> "Music"
    else -> "Movie"
}
