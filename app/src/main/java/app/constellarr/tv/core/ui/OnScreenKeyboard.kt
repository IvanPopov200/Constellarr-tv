package app.constellarr.tv.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.theme.ConstellarrColors

private sealed interface KeySpec {
    val span: Int

    data class Char(val value: String) : KeySpec {
        override val span = 1
    }

    data object Space : KeySpec {
        override val span = 2
    }

    data object Delete : KeySpec {
        override val span = 2
    }
}

private val KEY_ROWS: List<List<KeySpec>> = listOf(
    "abcdefg", "hijklmn", "opqrstu", "vwxyz12", "3456789",
).map { row -> row.map { KeySpec.Char(it.toString()) } } +
    listOf(listOf(KeySpec.Char("0"), KeySpec.Char("-"), KeySpec.Char("'"), KeySpec.Space, KeySpec.Delete))

private val KeySize = 36.dp
private val KeyGap = 4.5.dp

/**
 * A 7-column letter grid that types without the system keyboard, so search results stay visible
 * while typing. Long-press delete clears the query.
 */
@Composable
fun OnScreenKeyboard(
    onText: (String) -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    firstKeyFocus: FocusRequester? = null,
    onVoice: (() -> Unit)? = null,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(KeyGap)) {
        KEY_ROWS.forEachIndexed { rowIndex, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(KeyGap)) {
                row.forEachIndexed { keyIndex, key ->
                    val width = KeySize * key.span + KeyGap * (key.span - 1)
                    val focusModifier = if (rowIndex == 0 && keyIndex == 0 && firstKeyFocus != null) {
                        Modifier.focusRequester(firstKeyFocus)
                    } else {
                        Modifier
                    }
                    when (key) {
                        is KeySpec.Char -> KeyboardKey(
                            label = key.value,
                            width = width,
                            onClick = { onText(key.value) },
                            modifier = focusModifier,
                        )
                        KeySpec.Space -> KeyboardKey(
                            icon = Icons.Rounded.SpaceBar,
                            contentDescription = "Space",
                            width = width,
                            onClick = { onText(" ") },
                            modifier = focusModifier,
                        )
                        KeySpec.Delete -> KeyboardKey(
                            icon = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = "Delete. Hold to clear.",
                            width = width,
                            onClick = onDelete,
                            onLongClick = onClear,
                            modifier = focusModifier,
                        )
                    }
                }
            }
        }
        if (onVoice != null) {
            KeyboardKey(
                label = "Voice search",
                icon = Icons.Rounded.Mic,
                width = KeySize * 7 + KeyGap * 6,
                onClick = onVoice,
            )
        }
    }
}

@Composable
private fun KeyboardKey(
    width: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: ImageVector? = null,
    contentDescription: String? = null,
    onLongClick: (() -> Unit)? = null,
) {
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.size(width, KeySize),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(6.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.Raised,
            contentColor = Marquee.Meta,
            focusedContainerColor = ConstellarrColors.Foreground,
            focusedContentColor = ConstellarrColors.Background,
            pressedContainerColor = ConstellarrColors.Foreground.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.Background,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f, pressedScale = 0.96f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = contentDescription ?: label, modifier = Modifier.size(16.dp))
            }
            if (label != null) {
                Text(
                    if (label.length == 1) label.uppercase() else label,
                    style = Marquee.ButtonText.copy(fontSize = if (label.length == 1) 14.sp else 12.sp),
                )
            }
        }
    }
}
