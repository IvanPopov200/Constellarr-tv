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
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
    val shape = RoundedCornerShape(ConstellarrRadius.Md)
    val interactive = enabled && !busy
    val contentTint = if (destructive) ConstellarrColors.Destructive else ConstellarrColors.Foreground
    val restBorderColor = if (destructive) {
        ConstellarrColors.Destructive.copy(alpha = 0.45f)
    } else {
        ConstellarrColors.BorderStrong
    }
    val focusedBorderColor = if (destructive) ConstellarrColors.Destructive else ConstellarrColors.Foreground
    val container = if (destructive) {
        ConstellarrColors.Destructive.copy(alpha = 0.14f)
    } else {
        ConstellarrColors.Raised
    }
    val focusedContainer = if (destructive) {
        ConstellarrColors.Destructive.copy(alpha = 0.24f)
    } else {
        ConstellarrColors.Accent
    }

    Surface(
        onClick = { if (interactive) onClick() },
        enabled = interactive,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            contentColor = contentTint,
            focusedContainerColor = focusedContainer,
            focusedContentColor = contentTint,
            pressedContainerColor = ConstellarrColors.Secondary,
            pressedContentColor = contentTint,
            disabledContainerColor = ConstellarrColors.Card,
            disabledContentColor = ConstellarrColors.FaintForeground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = FocusScale, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, restBorderColor), shape = shape),
            focusedBorder = Border(
                border = BorderStroke(FocusBorderWidth, focusedBorderColor),
                shape = shape,
            ),
        ),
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
    val shape = RoundedCornerShape(ConstellarrRadius.Full)
    val container = if (selected) ConstellarrColors.Primary else ConstellarrColors.Card
    val content = if (selected) ConstellarrColors.PrimaryForeground else ConstellarrColors.Foreground
    val countColor = if (selected) {
        ConstellarrColors.PrimaryForeground.copy(alpha = 0.72f)
    } else {
        ConstellarrColors.MutedForeground
    }

    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            contentColor = content,
            focusedContainerColor = if (selected) Color.White else ConstellarrColors.Raised,
            focusedContentColor = content,
            pressedContainerColor = ConstellarrColors.Accent,
            pressedContentColor = ConstellarrColors.Foreground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = FocusScale, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                border = BorderStroke(1.dp, if (selected) ConstellarrColors.Primary else ConstellarrColors.Border),
                shape = shape,
            ),
            focusedBorder = Border(
                border = BorderStroke(FocusBorderWidth, ConstellarrColors.Foreground),
                shape = shape,
            ),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                style = ConstellarrType.Label.copy(
                    color = content,
                    fontWeight = FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
            if (count != null) {
                Text(
                    text = count.toString(),
                    style = ConstellarrType.Caption.copy(
                        color = countColor,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                )
            }
        }
    }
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
fun TvPosterCard(
    title: String,
    subtitle: String? = null,
    artwork: ArtworkRequest? = null,
    kind: MediaKind = MediaKind.Movie,
    status: StatusModel? = null,
    inLibrary: Boolean = false,
    rating: Double? = null,
    progress: Float? = null,
    rank: Int? = null,
    width: Dp = 156.dp,
    onClick: () -> Unit,
    onFocused: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val posterShape = ShapeLg
    val rankGutter = if (rank != null) 28.dp else 0.dp
    // Read focusedState only inside PosterTitle so D-pad navigation skips card recomposition without offscreen FBOs.
    val focusedState = remember { mutableStateOf(false) }
    val showStatusLine = status != null && !inLibrary

    Column(
        modifier = modifier.width(width + rankGutter),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            if (rank != null) {
                Text(
                    text = rank.toString(),
                    style = ConstellarrType.HeroTitle.copy(
                        fontSize = if (rank >= 10) 54.sp else 64.sp,
                        lineHeight = 60.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-3).sp,
                        fontFeatureSettings = "tnum",
                        color = ConstellarrColors.Foreground,
                        shadow = Shadow(
                            color = Color.Black.copy(alpha = 0.9f),
                            offset = Offset(0f, 3f),
                            blurRadius = 10f,
                        ),
                    ),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(bottom = 2.dp),
                )
            }

            Surface(
                onClick = onClick,
                modifier = Modifier
                    .padding(start = rankGutter)
                    .width(width)
                    .aspectRatio(2f / 3f)
                    .onFocusChanged { state ->
                        val nowFocused = state.isFocused
                        if (nowFocused && !focusedState.value) {
                            onFocused?.invoke()
                        }
                        focusedState.value = nowFocused
                    },
                shape = ClickableSurfaceDefaults.shape(shape = posterShape),
                colors = ClickableSurfaceDefaults.colors(
                    containerColor = ConstellarrColors.Raised,
                    contentColor = ConstellarrColors.Foreground,
                    focusedContainerColor = ConstellarrColors.Raised,
                    focusedContentColor = ConstellarrColors.Foreground,
                ),
                scale = ClickableSurfaceDefaults.scale(focusedScale = FocusScale, pressedScale = 0.98f),
                border = ClickableSurfaceDefaults.border(
                    border = Border(border = BorderStroke(1.dp, ConstellarrColors.Border), shape = posterShape),
                    focusedBorder = Border(
                        border = BorderStroke(FocusBorderWidth, ConstellarrColors.Foreground),
                        shape = posterShape,
                    ),
                ),
                glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ConstellarrImage(
                        request = artwork,
                        contentDescription = title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        error = { PosterFallbackCard(title = title, kind = kind) },
                    )

                    if (rating != null && rating > 0.0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp),
                        ) {
                            TvRatingPill(rating = rating)
                        }
                    }

                    if (inLibrary) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(
                                    end = 8.dp,
                                    bottom = if (progress != null) 14.dp else 8.dp,
                                )
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(ConstellarrColors.Success),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "In library",
                                tint = ConstellarrColors.Background,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }

                    if (progress != null) {
                        TvProgressBar(
                            percent = progress,
                            active = true,
                            flush = true,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier.padding(start = rankGutter),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            PosterTitle(title = title, focusedState = focusedState)
            when {
                showStatusLine -> {
                    val tint = status.tone.color()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                !subtitle.isNullOrBlank() -> {
                    Text(
                        text = subtitle,
                        style = ConstellarrType.Caption.copy(
                            color = ConstellarrColors.FaintForeground,
                            fontFeatureSettings = "tnum",
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
fun TvWatchCard(
    title: String,
    detail: String? = null,
    footnote: String? = null,
    artwork: ArtworkRequest? = null,
    kind: MediaKind = MediaKind.Movie,
    progress: Float? = null,
    onClick: () -> Unit,
    onFocused: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val cardShape = ShapeXl
    val miniPosterShape = ShapeMd
    val wasFocused = remember { BooleanArray(1) }

    Surface(
        onClick = onClick,
        modifier = modifier
            .width(308.dp)
            .height(114.dp)
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (nowFocused && !wasFocused[0]) {
                    onFocused?.invoke()
                }
                wasFocused[0] = nowFocused
            },
        shape = ClickableSurfaceDefaults.shape(shape = cardShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = ConstellarrColors.Card,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Raised,
            focusedContentColor = ConstellarrColors.Foreground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = FocusScale, pressedScale = 0.98f),
        border = ClickableSurfaceDefaults.border(
            border = Border(border = BorderStroke(1.dp, ConstellarrColors.Border), shape = cardShape),
            focusedBorder = Border(
                border = BorderStroke(FocusBorderWidth, ConstellarrColors.Foreground),
                shape = cardShape,
            ),
        ),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Soft tinted backdrop wash drawn with painter alpha (avoids offscreen GPU saveLayer).
            ConstellarrImage(
                request = artwork,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alpha = 0.24f,
                crossfadeMillis = 0,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(WatchCardScrimBrush),
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = ConstellarrSpace.Md, vertical = ConstellarrSpace.Md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
            ) {
                Box(
                    modifier = Modifier
                        .width(56.dp)
                        .height(84.dp)
                        .clip(miniPosterShape)
                        .background(ConstellarrColors.Raised)
                        .border(1.dp, ConstellarrColors.BorderStrong, miniPosterShape),
                ) {
                    ConstellarrImage(
                        request = artwork,
                        contentDescription = title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        crossfadeMillis = 0,
                        error = { PosterFallbackCard(title = title, kind = kind, compact = true) },
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = title,
                        style = ConstellarrType.Section,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!detail.isNullOrBlank()) {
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
                    if (!footnote.isNullOrBlank()) {
                        Text(
                            text = footnote,
                            style = ConstellarrType.Caption.copy(
                                color = ConstellarrColors.FaintForeground,
                                fontFeatureSettings = "tnum",
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(ConstellarrColors.Primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Play",
                        tint = ConstellarrColors.PrimaryForeground,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            if (progress != null) {
                TvProgressBar(
                    percent = progress,
                    active = true,
                    flush = true,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

@Composable
fun TvHeroBanner(
    eyebrow: String? = null,
    title: String,
    meta: String? = null,
    summary: String? = null,
    backdrop: ArtworkRequest? = null,
    poster: ArtworkRequest? = null,
    logo: ArtworkRequest? = null,
    kind: MediaKind = MediaKind.Movie,
    rating: Double? = null,
    status: StatusModel? = null,
    progress: Float? = null,
    primaryAction: (@Composable () -> Unit)? = null,
    secondaryAction: (@Composable () -> Unit)? = null,
    height: Dp = 336.dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(ConstellarrColors.Background),
    ) {
        val heroArt = backdrop ?: poster
        if (heroArt != null) {
            ConstellarrImage(
                request = heroArt,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                alpha = if (backdrop != null) 0.86f else 0.45f,
            )
        } else {
            val fallbackHue = kind.hueColor()
            val fallbackBrush = remember(fallbackHue) {
                Brush.linearGradient(
                    colors = listOf(
                        fallbackHue.copy(alpha = 0.14f),
                        ConstellarrColors.Card,
                        ConstellarrColors.Background,
                    ),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(fallbackBrush),
            )
        }

        // Combined left-to-right scrim and vertical vignette cached per layout size.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val horizontal = Brush.horizontalGradient(
                        0.0f to ConstellarrColors.Background.copy(alpha = 0.92f),
                        0.48f to ConstellarrColors.Background.copy(alpha = 0.64f),
                        0.82f to ConstellarrColors.Background.copy(alpha = 0.18f),
                        1.0f to Color.Transparent,
                    )
                    val vertical = Brush.verticalGradient(
                        0.0f to ConstellarrColors.Background.copy(alpha = 0.36f),
                        0.30f to Color.Transparent,
                        0.68f to ConstellarrColors.Background.copy(alpha = 0.72f),
                        1.0f to ConstellarrColors.Background,
                    )
                    onDrawBehind {
                        drawRect(brush = horizontal)
                        drawRect(brush = vertical)
                    }
                },
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = ConstellarrSpace.OverscanHorizontal,
                    vertical = ConstellarrSpace.OverscanVertical,
                ),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!eyebrow.isNullOrBlank()) {
                    TvGlassPill(highlight = true) {
                        Text(
                            text = eyebrow,
                            style = ConstellarrType.Caption.copy(
                                color = ConstellarrColors.Foreground,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            maxLines = 1,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.size(1.dp))
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
                ) {
                    if (status != null) {
                        TvStatusPill(status = status)
                    }
                    if (rating != null && rating > 0.0) {
                        TvRatingPill(rating = rating)
                    }
                }
            }

            Column(
                modifier = Modifier.widthIn(max = 580.dp),
                verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Sm),
            ) {
                if (logo != null) {
                    ConstellarrImage(
                        request = logo,
                        contentDescription = title,
                        modifier = Modifier
                            .width(260.dp)
                            .height(72.dp),
                        contentScale = ContentScale.Fit,
                        alignment = Alignment.BottomStart,
                        error = {
                            Text(
                                text = title,
                                style = ConstellarrType.HeroTitle,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                } else {
                    Text(
                        text = title,
                        style = ConstellarrType.HeroTitle.copy(
                            shadow = Shadow(
                                color = Color.Black.copy(alpha = 0.65f),
                                offset = Offset(0f, 2f),
                                blurRadius = 10f,
                            ),
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!meta.isNullOrBlank()) {
                    Text(
                        text = meta,
                        style = ConstellarrType.Figures.copy(color = ConstellarrColors.MutedForeground),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = ConstellarrType.Body.copy(
                            color = ConstellarrColors.Foreground.copy(alpha = 0.84f),
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (progress != null) {
                    TvProgressBar(
                        percent = progress,
                        active = true,
                        modifier = Modifier
                            .widthIn(max = 320.dp)
                            .padding(top = ConstellarrSpace.Xs),
                    )
                }

                if (primaryAction != null || secondaryAction != null) {
                    Row(
                        modifier = Modifier.padding(top = ConstellarrSpace.Sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
                    ) {
                        primaryAction?.invoke()
                        secondaryAction?.invoke()
                    }
                }
            }
        }
    }
}

@Composable
fun TvMediaRail(
    title: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = ConstellarrSpace.OverscanHorizontal),
    itemSpacing: Dp = ConstellarrSpace.Lg,
    content: LazyListScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
    ) {
        TvSectionHeader(
            title = title,
            actionLabel = actionLabel,
            onActionClick = onActionClick,
            modifier = Modifier.padding(horizontal = ConstellarrSpace.OverscanHorizontal),
        )
        LazyRow(
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(itemSpacing),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = ConstellarrSpace.Xs),
            content = content,
        )
    }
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
    val initialFocusRequester = remember { FocusRequester() }
    val dialogShape = RoundedCornerShape(ConstellarrRadius.Xl)

    LaunchedEffect(Unit) {
        initialFocusRequester.requestFocus()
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
                .widthIn(min = 380.dp, max = 520.dp)
                .clip(dialogShape)
                .background(ConstellarrColors.Raised)
                .border(1.dp, ConstellarrColors.BorderStrong, dialogShape)
                .padding(ConstellarrSpace.Xl),
            verticalArrangement = Arrangement.spacedBy(ConstellarrSpace.Md),
        ) {
            Text(
                text = title,
                style = ConstellarrType.MediaTitle,
            )
            Text(
                text = message,
                style = ConstellarrType.Body.copy(color = ConstellarrColors.MutedForeground),
            )

            if (!error.isNullOrBlank()) {
                Text(
                    text = error,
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
                    label = cancelLabel,
                    onClick = onDismiss,
                    enabled = !busy,
                    modifier = if (destructive) Modifier.focusRequester(initialFocusRequester) else Modifier,
                )
                if (destructive) {
                    TvSecondaryButton(
                        label = confirmLabel,
                        onClick = onConfirm,
                        busy = busy,
                        enabled = !busy,
                        destructive = true,
                    )
                } else {
                    TvPrimaryButton(
                        label = confirmLabel,
                        onClick = onConfirm,
                        busy = busy,
                        enabled = !busy,
                        modifier = Modifier.focusRequester(initialFocusRequester),
                    )
                }
            }
        }
    }
}
