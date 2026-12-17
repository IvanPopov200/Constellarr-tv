package app.constellarr.tv.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrType
import java.util.Locale

// Exact 6-star constellation mark from Constellarr/frontend/src/components/brand-mark.tsx (24x24 viewBox).
@Composable
fun ConstellarrBrandMark(
    modifier: Modifier = Modifier,
    color: Color = ConstellarrColors.Foreground,
) {
    Spacer(
        modifier = modifier
            .size(22.dp)
            .drawWithCache {
                val sx = size.width / 24f
                val sy = size.height / 24f
                val unit = (sx + sy) * 0.5f
                val stroke = Stroke(
                    width = 0.9f * unit,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val path = Path().apply {
                    moveTo(5f * sx, 6f * sy)
                    lineTo(12f * sx, 4f * sy)
                    lineTo(18f * sx, 8f * sy)
                    moveTo(5f * sx, 6f * sy)
                    lineTo(9f * sx, 13f * sy)
                    lineTo(15f * sx, 17f * sy)
                    lineTo(18f * sx, 8f * sy)
                    moveTo(15f * sx, 17f * sy)
                    lineTo(20f * sx, 15f * sy)
                }
                val lineColor = color.copy(alpha = 0.5f)
                val c1 = Offset(5f * sx, 6f * sy)
                val c2 = Offset(12f * sx, 4f * sy)
                val c3 = Offset(18f * sx, 8f * sy)
                val c4 = Offset(9f * sx, 13f * sy)
                val c5 = Offset(15f * sx, 17f * sy)
                val c6 = Offset(20f * sx, 15f * sy)
                onDrawBehind {
                    drawPath(path = path, color = lineColor, style = stroke)
                    drawCircle(color = color, radius = 1.4f * unit, center = c1)
                    drawCircle(color = color, radius = 1.1f * unit, center = c2)
                    drawCircle(color = color, radius = 1.6f * unit, center = c3)
                    drawCircle(color = color, radius = 1.2f * unit, center = c4)
                    drawCircle(color = color, radius = 1.4f * unit, center = c5)
                    drawCircle(color = color, radius = 1.0f * unit, center = c6)
                }
            },
    )
}

fun avatarInitials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase(Locale.ROOT)
        else -> "${parts.first().first()}${parts.last().first()}".uppercase(Locale.ROOT)
    }
}

@Composable
fun TvAvatar(
    name: String,
    size: Dp = 28.dp,
    containerColor: Color = ConstellarrColors.Raised,
    contentColor: Color = ConstellarrColors.Foreground,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(containerColor)
            .border(1.dp, ConstellarrColors.BorderStrong, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = avatarInitials(name),
            style = ConstellarrType.Caption.copy(
                color = contentColor,
                fontSize = (size.value * 0.38f).sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
        )
    }
}

// Single-line Material text fields consume D-pad Up/Down internally; forward them so TV remotes never get trapped.
fun Modifier.tvDpadTextNavigation(focusManager: FocusManager): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    when (event.key) {
        Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
        Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
        else -> false
    }
}
