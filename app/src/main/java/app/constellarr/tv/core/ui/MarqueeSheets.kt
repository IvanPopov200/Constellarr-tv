package app.constellarr.tv.core.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.theme.ConstellarrColors
import kotlinx.coroutines.delay
import androidx.compose.runtime.withFrameNanos

@Immutable
data class SheetAction(
    val label: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val note: String? = null,
    val destructive: Boolean = false,
    /** Admin-only actions sit apart from viewing actions, under a divider. */
    val admin: Boolean = false,
    val enabled: Boolean = true,
)

/** OK on a remote: D-pad centre, or Enter on remotes and keyboards that send it. */
internal fun KeyEvent.isConfirmKey(): Boolean =
    key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

private val SheetTitle = Marquee.HeroTitle.copy(fontSize = 20.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em)
private val SheetSub = Marquee.MetaText.copy(fontSize = 12.sp, lineHeight = 17.sp, color = Marquee.Muted)
private val SheetLead = Marquee.PlotText.copy(fontSize = 13.sp, lineHeight = 20.sp, color = Marquee.Meta)

/** The right-hand side panel all Marquee sheets share. */
@Composable
fun MarqueeSidePanel(
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (dismissible) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = dismissible,
            decorFitsSystemWindows = false,
        ),
    ) {
        // A long press on OK opens a sheet while the key is still held. The key's repeats and its
        // release then reach the sheet and would press its first option, so the sheet ignores OK
        // until a press starts inside it.
        var confirmArmed by remember { mutableStateOf(false) }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .onPreviewKeyEvent { event ->
                    if (!event.isConfirmKey()) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                        confirmArmed = true
                    }
                    !confirmArmed
                },
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(340.dp)
                    .background(ConstellarrColors.Raised)
                    .background(Color.White.copy(alpha = 0.02f))
                    .padding(horizontal = 28.dp, vertical = 40.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SheetOption(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    note: String? = null,
    destructive: Boolean = false,
    checked: Boolean = false,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(7.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = if (destructive) ConstellarrColors.Destructive else ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Foreground,
            focusedContentColor = if (destructive) ConstellarrColors.Destructive else ConstellarrColors.Background,
            pressedContainerColor = ConstellarrColors.Foreground.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.Background,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = ConstellarrColors.Foreground.copy(alpha = 0.4f),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 0.98f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(15.dp))
            Text(
                label,
                style = Marquee.ButtonText.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (note != null) {
                Text(note, style = Marquee.SubCaption.copy(fontSize = 10.5.sp, color = Marquee.Faint), maxLines = 1)
            }
            if (checked) Icon(Icons.Rounded.Check, contentDescription = "Selected", modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
private fun SheetHeader(title: String, subtitle: String?) {
    Text(title, style = SheetTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (!subtitle.isNullOrBlank()) {
        Text(subtitle, style = SheetSub, modifier = Modifier.padding(top = 3.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    Spacer(Modifier.height(14.dp))
}

/**
 * The action sheet that Menu or a long press on OK opens: viewing actions first, admin-only
 * actions apart under a divider. Each action closes the sheet before it runs.
 */
@Composable
fun MarqueeActionSheet(
    title: String,
    actions: List<SheetAction>,
    onDismiss: () -> Unit,
    subtitle: String? = null,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        try {
            first.requestFocus()
        } catch (_: IllegalStateException) {
            // The sheet closed before it could take focus.
        }
    }
    MarqueeSidePanel(onDismiss = onDismiss) {
        Column {
            SheetHeader(title, subtitle)
            val viewing = actions.filter { !it.admin }
            val admin = actions.filter { it.admin }
            val ordered = viewing + admin
            ordered.forEachIndexed { index, action ->
                if (action.admin && index == viewing.size && viewing.isNotEmpty()) {
                    Box(
                        Modifier
                            .padding(vertical = 9.dp)
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(ConstellarrColors.Border),
                    )
                    Text("Admin", style = Marquee.SubCaption.copy(color = Marquee.Faint), modifier = Modifier.padding(start = 14.dp, bottom = 4.dp))
                }
                SheetOption(
                    label = action.label,
                    icon = action.icon,
                    note = action.note,
                    destructive = action.destructive,
                    enabled = action.enabled,
                    onClick = {
                        onDismiss()
                        action.onClick()
                    },
                    modifier = if (index == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
        }
    }
}

/** A single-choice sheet, such as Genre or Sort. Focus starts on the current choice. */
@Composable
fun <T> MarqueeOptionSheet(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    subtitle: String? = null,
) {
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        try {
            requester.requestFocus()
        } catch (_: IllegalStateException) {
            // The sheet closed before it could take focus.
        }
    }
    MarqueeSidePanel(onDismiss = onDismiss) {
        Column {
            SheetHeader(title, subtitle)
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                itemsIndexed(options, key = { index, _ -> index }) { index, (value, label) ->
                    SheetOption(
                        label = label,
                        checked = value == selected,
                        onClick = {
                            onDismiss()
                            onSelect(value)
                        },
                        modifier = if (index == selectedIndex) Modifier.focusRequester(requester) else Modifier,
                    )
                }
            }
        }
    }
}

/**
 * Confirms a request, an approval decision or a download before anything is sent. Focus starts on
 * Cancel for destructive choices and on the confirm button otherwise.
 */
@Composable
fun MarqueeConfirmSheet(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    cancelLabel: String = "Cancel",
    destructive: Boolean = false,
    busy: Boolean = false,
    error: String? = null,
    extra: (@Composable () -> Unit)? = null,
) {
    val confirmFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        try {
            if (destructive) cancelFocus.requestFocus() else confirmFocus.requestFocus()
        } catch (_: IllegalStateException) {
            // The sheet closed before it could take focus.
        }
    }
    MarqueeSidePanel(onDismiss = onDismiss, dismissible = !busy) {
        Column {
            SheetHeader(title, null)
            Text(message, style = SheetLead)
            if (extra != null) {
                Spacer(Modifier.height(12.dp))
                extra()
            }
            if (!error.isNullOrBlank()) {
                Text(
                    error,
                    style = SheetLead.copy(color = ConstellarrColors.Destructive),
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            Spacer(Modifier.height(20.dp))
            Box {
                SheetOption(
                    label = if (busy) "Sending…" else confirmLabel,
                    destructive = destructive,
                    enabled = !busy,
                    onClick = onConfirm,
                    modifier = Modifier.focusRequester(confirmFocus),
                )
                if (busy) {
                    CircularProgressIndicator(
                        color = ConstellarrColors.Foreground,
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 14.dp)
                            .size(14.dp),
                    )
                }
            }
            SheetOption(
                label = cancelLabel,
                enabled = !busy,
                onClick = onDismiss,
                modifier = Modifier.focusRequester(cancelFocus),
            )
        }
    }
}

/** A short confirmation line at the bottom of the screen, such as "Marked as watched". */
class MarqueeToastState {
    var message by mutableStateOf<String?>(null)
        private set
    private var serial by mutableIntStateOf(0)

    fun show(text: String) {
        message = text
        serial++
    }

    internal val key: Int get() = serial

    internal fun clear() {
        message = null
    }
}

@Composable
fun rememberMarqueeToast(): MarqueeToastState = remember { MarqueeToastState() }

@Composable
fun MarqueeToastHost(state: MarqueeToastState, modifier: Modifier = Modifier) {
    val text = state.message
    LaunchedEffect(state.key) {
        if (state.message != null) {
            delay(3200)
            state.clear()
        }
    }
    if (text != null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Text(
                text = text,
                style = Marquee.ButtonText.copy(color = ConstellarrColors.Foreground, fontWeight = FontWeight.Medium),
                modifier = Modifier
                    .padding(bottom = 28.dp)
                    .widthIn(max = 560.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(ConstellarrColors.Raised)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}
