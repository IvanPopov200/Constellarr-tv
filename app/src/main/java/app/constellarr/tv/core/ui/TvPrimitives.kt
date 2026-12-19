package app.constellarr.tv.core.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrRadius
import app.constellarr.tv.core.theme.ConstellarrSpace
import app.constellarr.tv.core.theme.ConstellarrType
import java.util.Locale

private val FocusBorderWidth = 2.dp
private const val FocusScale = 1.04f
private val PosterFallbackBase = Color(0xFF17171B)
private val PosterFallbackDeep = Color(0xFF0E0E11)
private val ShapeZero = RoundedCornerShape(0.dp)
private val ShapeMd = RoundedCornerShape(ConstellarrRadius.Md)
private val ShapeLg = RoundedCornerShape(ConstellarrRadius.Lg)
private val ShapeXl = RoundedCornerShape(ConstellarrRadius.Xl)
private val ShapeFull = RoundedCornerShape(ConstellarrRadius.Full)
private val WatchCardScrimBrush = Brush.horizontalGradient(
    colors = listOf(
        ConstellarrColors.Card.copy(alpha = 0.92f),
        ConstellarrColors.Card.copy(alpha = 0.80f),
        ConstellarrColors.Background.copy(alpha = 0.88f),
    ),
)
private val LocalSkeletonAlpha = staticCompositionLocalOf<State<Float>?> { null }

@Composable
fun TvProgressBar(
    percent: Float,
    active: Boolean,
    flush: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val clamped = if (percent.isFinite()) (percent / 100f).coerceIn(0f, 1f) else 0f
    val height = if (flush) 3.dp else 4.dp
    val shape = if (flush) ShapeZero else ShapeFull
    val fillColor = if (active) ConstellarrColors.Signal else ConstellarrColors.MutedForeground

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.16f)),
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(clamped)
                    .background(fillColor),
            )
        }
    }
}

@Composable
private fun LivePulseDot(
    color: Color,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "live-status-pulse")
    val alphaState = transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live-status-alpha",
    )
    Spacer(
        modifier = modifier
            .size(6.dp)
            .drawBehind {
                drawCircle(color = color.copy(alpha = alphaState.value))
            },
    )
}

@Composable
fun TvGlassPill(
    modifier: Modifier = Modifier,
    highlight: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val background = if (highlight) Color(0x24F5F5F7) else ConstellarrColors.GlassBackground
    val borderColor = if (highlight) Color(0x3DFFFFFF) else ConstellarrColors.GlassBorder
    Row(
        modifier = modifier
            .clip(ShapeFull)
            .background(background)
            .border(1.dp, borderColor, ShapeFull)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        content = content,
    )
}

@Composable
fun TvStatusPill(
    status: StatusModel,
    modifier: Modifier = Modifier,
    wrap: Boolean = false,
) {
    val tint = status.tone.color()
    TvGlassPill(modifier = modifier) {
        if (status.live) {
            LivePulseDot(color = tint)
        }
        Text(
            text = status.label,
            style = ConstellarrType.Caption.copy(
                color = tint,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            maxLines = if (wrap) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun TvRatingPill(
    rating: Double,
    modifier: Modifier = Modifier,
) {
    if (!rating.isFinite() || rating <= 0.0) return
    TvGlassPill(modifier = modifier) {
        Icon(
            imageVector = Icons.Rounded.Star,
            contentDescription = null,
            tint = ConstellarrColors.HueMovies,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = String.format(Locale.US, "%.1f", rating),
            style = ConstellarrType.Caption.copy(
                color = ConstellarrColors.Foreground,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            maxLines = 1,
        )
    }
}

@Composable
fun TvPrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    busy: Boolean = false,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(ConstellarrRadius.Md)
    val interactive = enabled && !busy
    Surface(
        onClick = { if (interactive) onClick() },
        enabled = interactive,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color(0xFFE4E4E7),
            contentColor = ConstellarrColors.PrimaryForeground,
            focusedContainerColor = Color.White,
            focusedContentColor = ConstellarrColors.PrimaryForeground,
            pressedContainerColor = ConstellarrColors.Primary.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.PrimaryForeground,
            disabledContainerColor = ConstellarrColors.Primary.copy(alpha = 0.35f),
            disabledContentColor = ConstellarrColors.PrimaryForeground.copy(alpha = 0.65f),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(
                border = BorderStroke(2.dp, Color.White),
                shape = shape,
            ),
        ),
        glow = ClickableSurfaceDefaults.glow(
            focusedGlow = Glow(
                elevationColor = Color.White.copy(alpha = 0.28f),
                elevation = 12.dp,
            ),
        ),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.alpha(if (busy) 0f else 1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = ConstellarrColors.PrimaryForeground,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = label,
                    style = ConstellarrType.Label.copy(
                        color = ConstellarrColors.PrimaryForeground,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = ConstellarrColors.PrimaryForeground,
                )
            }
        }
    }
}

@Composable
fun TvSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    busy: Boolean = false,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    // Marquee button: translucent at rest, solid when focused, so focus reads at a glance.
    val shape = RoundedCornerShape(7.dp)
    val interactive = enabled && !busy
    var focused by remember { mutableStateOf(false) }
    val contentTint = when {
        focused && destructive -> Color.White
        focused -> ConstellarrColors.Background
        destructive -> ConstellarrColors.Destructive
        else -> ConstellarrColors.Foreground
    }
    val container = if (destructive) ConstellarrColors.Destructive.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.14f)
    val focusedContainer = if (destructive) ConstellarrColors.Destructive else ConstellarrColors.Foreground

    Surface(
        onClick = { if (interactive) onClick() },
        enabled = interactive,
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            contentColor = contentTint,
            focusedContainerColor = focusedContainer,
            focusedContentColor = contentTint,
            pressedContainerColor = focusedContainer.copy(alpha = 0.85f),
            pressedContentColor = contentTint,
            disabledContainerColor = Color.White.copy(alpha = 0.06f),
            disabledContentColor = ConstellarrColors.FaintForeground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f, pressedScale = 0.98f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier.alpha(if (busy) 0f else 1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (enabled) contentTint else ConstellarrColors.FaintForeground,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = label,
                    style = ConstellarrType.Label.copy(
                        color = if (enabled) contentTint else ConstellarrColors.FaintForeground,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = contentTint,
                )
            }
        }
    }
}

@Composable
fun TvFilterChip(
    label: String,
    selected: Boolean,
    count: Int? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Selected is an underline; focus is a white pill. The two never look alike.
    MarqueeTab(
        label = label,
        selected = selected,
        count = count,
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
fun TvSectionHeader(
    title: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = ConstellarrType.Heading,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!actionLabel.isNullOrBlank() && onActionClick != null) {
            Spacer(modifier = Modifier.width(ConstellarrSpace.Md))
            TvSecondaryButton(
                label = actionLabel,
                onClick = onActionClick,
            )
        }
    }
}

@Composable
internal fun PosterFallbackCard(
    title: String,
    kind: MediaKind,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val hue = kind.hueColor()
    val brush = remember(hue) {
        Brush.linearGradient(
            colors = listOf(
                hue.copy(alpha = 0.18f),
                PosterFallbackBase,
                PosterFallbackDeep,
            ),
        )
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(brush)
            .padding(if (compact) 8.dp else 14.dp),
        verticalArrangement = if (compact) Arrangement.Center else Arrangement.SpaceBetween,
        horizontalAlignment = if (compact) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Box(
            modifier = Modifier
                .size(if (compact) 6.dp else 8.dp)
                .clip(CircleShape)
                .background(hue.copy(alpha = 0.9f)),
        )
        if (!compact) {
            Text(
                text = title,
                style = ConstellarrType.Section.copy(
                    color = ConstellarrColors.Foreground.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PosterTitle(
    title: String,
    focusedState: State<Boolean>,
) {
    val focused = focusedState.value
    Text(
        text = title,
        style = ConstellarrType.Label.copy(
            color = if (focused) ConstellarrColors.Foreground else ConstellarrColors.Foreground.copy(alpha = 0.88f),
            fontWeight = FontWeight.SemiBold,
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun TvCallout(
    title: String,
    message: String? = null,
    tone: StatusTone = StatusTone.Neutral,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val ruleColor = tone.color()
    val shape = RoundedCornerShape(ConstellarrRadius.Lg)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ConstellarrColors.Card)
            .border(1.dp, ConstellarrColors.Border, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(if (message.isNullOrBlank()) 48.dp else 68.dp)
                .background(ruleColor),
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = ConstellarrSpace.Lg, vertical = ConstellarrSpace.Md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = ConstellarrType.Section.copy(
                        color = if (tone == StatusTone.Neutral) ConstellarrColors.Foreground else ruleColor,
                    ),
                )
                if (!message.isNullOrBlank()) {
                    Text(
                        text = message,
                        style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                    )
                }
            }
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                Spacer(modifier = Modifier.width(ConstellarrSpace.Lg))
                TvSecondaryButton(label = actionLabel, onClick = onAction)
            }
        }
    }
}

@Composable
fun TvEmptyState(
    title: String,
    message: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = ConstellarrSpace.Xl),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = title,
            style = ConstellarrType.Heading,
        )
        if (!message.isNullOrBlank()) {
            Text(
                text = message,
                style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
                modifier = Modifier.widthIn(max = 560.dp),
            )
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(modifier = Modifier.height(ConstellarrSpace.Sm))
            TvPrimaryButton(label = actionLabel, onClick = onAction)
        }
    }
}

@Composable
fun TvErrorState(
    title: String,
    message: String,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = "Try again",
    modifier: Modifier = Modifier,
) {
    TvCallout(
        title = title,
        message = message,
        tone = StatusTone.Destructive,
        actionLabel = if (onRetry != null) retryLabel else null,
        onAction = onRetry,
        modifier = modifier,
    )
}

@Composable
private fun rememberSkeletonAlpha(): State<Float> {
    val transition = rememberInfiniteTransition(label = "skeleton-pulse")
    return transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.75f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "skeleton-alpha",
    )
}

@Composable
private fun ProvideSharedSkeletonAlpha(content: @Composable () -> Unit) {
    if (LocalSkeletonAlpha.current != null) {
        content()
        return
    }
    val alphaState = rememberSkeletonAlpha()
    CompositionLocalProvider(LocalSkeletonAlpha provides alphaState, content = content)
}

@Composable
fun TvSkeletonBox(
    modifier: Modifier = Modifier,
    shape: Shape = ShapeMd,
) {
    val alphaState = LocalSkeletonAlpha.current ?: rememberSkeletonAlpha()
    Spacer(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                drawRect(color = ConstellarrColors.Raised.copy(alpha = alphaState.value))
            },
    )
}

@Composable
fun TvSkeletonPosterRail(
    modifier: Modifier = Modifier,
    titleWidth: Dp = 180.dp,
    itemCount: Int = 6,
    posterWidth: Dp = 156.dp,
) {
    ProvideSharedSkeletonAlpha {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        ) {
            TvSkeletonBox(
                modifier = Modifier
                    .padding(horizontal = ConstellarrSpace.OverscanHorizontal)
                    .width(titleWidth)
                    .height(20.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ConstellarrSpace.OverscanHorizontal),
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
            ) {
                repeat(itemCount) {
                    Column(
                        modifier = Modifier.width(posterWidth),
                        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                    ) {
                        TvSkeletonBox(
                            modifier = Modifier
                                .width(posterWidth)
                                .aspectRatio(2f / 3f),
                            shape = ShapeLg,
                        )
                        TvSkeletonBox(
                            modifier = Modifier
                                .fillMaxWidth(0.78f)
                                .height(14.dp),
                        )
                        TvSkeletonBox(
                            modifier = Modifier
                                .fillMaxWidth(0.45f)
                                .height(12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun TvSkeletonRows(
    rowCount: Int = 4,
    modifier: Modifier = Modifier,
) {
    ProvideSharedSkeletonAlpha {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        ) {
            repeat(rowCount) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ShapeLg)
                        .background(ConstellarrColors.Card)
                        .border(1.dp, ConstellarrColors.Border, ShapeLg)
                        .padding(ConstellarrSpace.Lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Lg),
                ) {
                    TvSkeletonBox(
                        modifier = Modifier
                            .width(48.dp)
                            .height(64.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                    ) {
                        TvSkeletonBox(
                            modifier = Modifier
                                .fillMaxWidth(0.55f)
                                .height(16.dp),
                        )
                        TvSkeletonBox(
                            modifier = Modifier
                                .fillMaxWidth(0.35f)
                                .height(12.dp),
                        )
                    }
                    TvSkeletonBox(
                        modifier = Modifier
                            .width(88.dp)
                            .height(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun TvLoadingSkeleton(
    modifier: Modifier = Modifier,
    showHero: Boolean = true,
    railCount: Int = 2,
) {
    ProvideSharedSkeletonAlpha {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Xl),
        ) {
            if (showHero) {
                TvSkeletonBox(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    shape = ShapeZero,
                )
            }
            repeat(railCount) {
                TvSkeletonPosterRail()
            }
        }
    }
}

@Composable
fun TvConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    cancelLabel: String = "Cancel",
    destructive: Boolean = false,
    busy: Boolean = false,
    error: String? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    MarqueeConfirmSheet(
        title = title,
        message = message,
        confirmLabel = confirmLabel,
        cancelLabel = cancelLabel,
        destructive = destructive,
        busy = busy,
        error = error,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}
