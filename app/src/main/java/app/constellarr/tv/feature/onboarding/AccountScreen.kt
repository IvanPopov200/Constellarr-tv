package app.constellarr.tv.feature.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.session.SessionManager
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.session.SignOutNotice
import app.constellarr.tv.core.session.signOutNotice
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.TvAvatar
import app.constellarr.tv.core.ui.TvCallout
import app.constellarr.tv.core.ui.TvConfirmDialog
import app.constellarr.tv.core.ui.TvGlassPill
import app.constellarr.tv.core.ui.TvSecondaryButton
import app.constellarr.tv.core.ui.TvStatusPill
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountScreen(
    sessionManager: SessionManager,
    signedIn: SessionState.SignedIn,
    sseConnected: Boolean,
    audioPassthrough: Boolean,
    onAudioPassthroughChange: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var showSignOutDialog by remember { mutableStateOf(false) }
    var signingOut by remember { mutableStateOf(false) }
    var activeNotice by remember { mutableStateOf<SignOutNotice?>(null) }

    val cardShape = RoundedCornerShape(ConstellarrRadius.Xl)
    val user = signedIn.user
    val accountName = user?.name?.takeIf { it.isNotBlank() }
        ?: if (signedIn.unreachable) "Unavailable offline" else "Loading account…"
    val formattedRoles = remember(user?.roles) {
        user?.roles.orEmpty().map(::formatRoleLabel).filter { it.isNotEmpty() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ConstellarrColors.Background),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 56.dp,
                    end = 56.dp,
                    top = 8.dp,
                    bottom = ConstellarrSpace.OverscanVertical,
                ),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
            ) {
            Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xs)) {
                Text(
                    text = "Account",
                    style = ConstellarrType.PageTitle,
                )
                Text(
                    text = "Signed-in connection, live updates, and TV playback settings.",
                    style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                )
            }

            activeNotice?.let { notice ->
                TvCallout(
                    title = notice.title,
                    message = notice.message,
                    tone = StatusTone.Signal,
                )
            }

            if (signedIn.unreachable) {
                TvCallout(
                    title = "Server unreachable",
                    message = "Constellarr could not be reached at ${signedIn.connection.serverUrl}.",
                    tone = StatusTone.Signal,
                    actionLabel = "Retry",
                    onAction = { sessionManager.recheckAuth() },
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(ConstellarrColors.Card)
                    .border(1.dp, ConstellarrColors.Border, cardShape)
                    .padding(ConstellarrSpace.Lg),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                ) {
                    TvAvatar(
                        name = accountName,
                        size = 44.dp,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xs)) {
                        Text(
                            text = accountName,
                            style = ConstellarrType.MediaTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (formattedRoles.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                            ) {
                                formattedRoles.forEach { role ->
                                    TvGlassPill(highlight = true) {
                                        Text(
                                            text = role,
                                            style = ConstellarrType.Caption.copy(
                                                color = ConstellarrColors.Foreground,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                        )
                                    }
                                }
                            }
                        } else if (user != null) {
                            Text(
                                text = "No roles assigned",
                                style = ConstellarrType.Caption,
                            )
                        }
                    }
                }

                HorizontalDivider(color = ConstellarrColors.Border)

                AccountDetailRow(
                    label = "Server",
                    value = signedIn.connection.serverUrl,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Live updates",
                        style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                    )
                    TvStatusPill(status = liveStreamStatus(sseConnected))
                }

                AccountDetailRow(
                    label = "Access",
                    value = if (signedIn.connection.minted) "Paired device token" else "Pasted API token",
                )
            }

            AccountDetailRow("Jellyfin", when {
                user == null -> "Checking…"
                user.jellyfinRemoved -> "Account removed"
                user.jellyfinId.isBlank() -> "Not linked"
                else -> "Linked"
            })
            Row(horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md)) {
                app.constellarr.tv.core.ui.ExternalButton("Support", "https://constellarr.stream/support/")
                app.constellarr.tv.core.ui.ExternalButton("Privacy", "https://constellarr.stream/privacy/")
                app.constellarr.tv.core.ui.ExternalButton("Terms", "https://constellarr.stream/terms/")
            }

            Column(verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm)) {
                Text(
                    text = "Playback",
                    style = ConstellarrType.Heading,
                )
                TvToggleRow(
                    title = "HDMI Audio Passthrough",
                    description = "Send surround sound (Dolby, DTS) directly to an AVR or soundbar via libVLC. Turn off if audio is silent or distorted.",
                    checked = audioPassthrough,
                    onToggle = { onAudioPassthroughChange(!audioPassthrough) },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                TvSecondaryButton(
                    label = "Sign out",
                    icon = Icons.AutoMirrored.Rounded.Logout,
                    destructive = true,
                    busy = signingOut,
                    enabled = !signingOut,
                    onClick = { showSignOutDialog = true },
                )
            }
            }
        }
    }

    if (showSignOutDialog) {
        val confirmMessage = if (signedIn.connection.minted) {
            "This TV will forget its saved connection and revoke its device token on the server."
        } else {
            "This TV will forget its saved connection. Your pasted API token will remain active on the server."
        }
        TvConfirmDialog(
            title = "Sign out of Constellarr?",
            message = confirmMessage,
            confirmLabel = "Sign out",
            cancelLabel = "Cancel",
            destructive = true,
            busy = signingOut,
            onConfirm = {
                if (signingOut) return@TvConfirmDialog
                signingOut = true
                scope.launch {
                    // Finish credential cleanup and revocation even if navigation leaves this screen.
                    val result = withContext(NonCancellable) {
                        sessionManager.signOut()
                    }
                    activeNotice = signOutNotice(result)
                    signingOut = false
                    showSignOutDialog = false
                }
            },
            onDismiss = {
                if (!signingOut) {
                    showSignOutDialog = false
                }
            },
        )
    }
}

@Composable
private fun AccountDetailRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
            modifier = Modifier.padding(end = ConstellarrSpace.Lg),
        )
        Text(
            text = value,
            style = ConstellarrType.Body.copy(fontWeight = FontWeight.Medium),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TvToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val shape = RoundedCornerShape(ConstellarrRadius.Xl)
    val trackColor = if (checked) ConstellarrColors.Success else ConstellarrColors.Accent
    val stateLabel = if (checked) "On" else "Off"
    val stateColor = if (checked) ConstellarrColors.Success else ConstellarrColors.MutedForeground

    Surface(
        onClick = onToggle,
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
            border = Border(border = BorderStroke(1.dp, ConstellarrColors.Border), shape = shape),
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
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xs),
            ) {
                Text(
                    text = title,
                    style = ConstellarrType.Section,
                )
                Text(
                    text = description,
                    style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                Text(
                    text = stateLabel,
                    style = ConstellarrType.Label.copy(
                        color = stateColor,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                Box(
                    modifier = Modifier
                        .width(46.dp)
                        .height(26.dp)
                        .clip(RoundedCornerShape(ConstellarrRadius.Full))
                        .background(trackColor)
                        .padding(3.dp),
                    contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(ConstellarrColors.Foreground),
                    )
                }
            }
        }
    }
}
