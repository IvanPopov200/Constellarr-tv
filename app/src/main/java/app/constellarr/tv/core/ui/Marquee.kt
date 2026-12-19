package app.constellarr.tv.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Star
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Surface
import app.constellarr.tv.core.theme.ConstellarrColors
import app.constellarr.tv.core.theme.ConstellarrType
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.size.Size as CoilSize
import java.util.Locale
import kotlinx.coroutines.launch

/** Marquee layout metrics, from the 1920×1080 design divided by the TV's 2× density. */
object Marquee {
    val Edge = 56.dp
    val TopBarTop = 20.dp
    val TopBarHeight = 64.dp
    val HeroTop = 75.dp
    val RowsTop = 300.dp
    val CardGap = 15.dp
    val LandscapeWidth = 208.dp
    val LandscapeHeight = 117.dp
    val PosterWidth = 99.dp
    val PosterHeight = 148.dp
    val EpisodeWidth = 200.dp
    val EpisodeHeight = 112.dp

    val Meta = Color(0xFFD1D1D6)
    val Plot = Color(0xFFC7C7CC)
    val Muted = Color(0xFFA1A1A6)
    val Faint = Color(0xFF8E8E93)
    val OnLight = Color(0xFF3A3A3C)
    val Glass = Color.White.copy(alpha = 0.14f)
    val GlassSoft = Color.White.copy(alpha = 0.10f)

    val HeroTitle = ConstellarrType.HeroTitle.copy(
        fontSize = 44.sp,
        lineHeight = 46.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.035).em,
        color = ConstellarrColors.Foreground,
    )
    val MetaText = ConstellarrType.Body.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, color = Meta)
    val PlotText = ConstellarrType.Body.copy(fontSize = 13.sp, lineHeight = 19.sp, color = Plot)
    val ContextText = ConstellarrType.Body.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = ConstellarrColors.Foreground)
    val RowTitle = ConstellarrType.Section.copy(fontSize = 14.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = ConstellarrColors.Foreground)
    /** No colour of its own: text inside focusable surfaces follows the surface's content colour. */
    val ButtonText = ConstellarrType.Label.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.Unspecified)
    val Caption = ConstellarrType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, color = ConstellarrColors.Foreground)
    val SubCaption = ConstellarrType.Caption.copy(fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium, color = Faint)
}

/** Opens the item's action sheet on the remote's Menu key. Long-press OK is handled by the card itself. */
fun Modifier.onMenuKey(onMenu: (() -> Unit)?): Modifier = if (onMenu == null) this else onKeyEvent { event ->
    if (event.key == Key.Menu) {
        if (event.type == KeyEventType.KeyUp) onMenu()
        true
    } else {
        false
    }
}

/**
 * A focusable card with the Marquee focus treatment: it grows in place and gains a white ring
 * outside a dark gap, so focus never moves the layout around it.
 */
@Composable
fun MarqueeCardFrame(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocusChange: (Boolean) -> Unit = {},
    radius: Dp = 6.dp,
    focusScale: Float = 1.05f,
    containerColor: Color = ConstellarrColors.Raised,
    focusedContainerColor: Color = containerColor,
    ring: Boolean = true,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) focusScale else 1f, tween(140), label = "card-scale")
    val shape = RoundedCornerShape(radius)
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier
            .onMenuKey(onLongClick)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    onFocusChange(it.isFocused)
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .drawBehind {
                if (focused && ring) {
                    val stroke = 2.dp.toPx()
                    val outset = 2.dp.toPx() + stroke / 2f
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(-outset, -outset),
                        size = Size(size.width + outset * 2f, size.height + outset * 2f),
                        cornerRadius = CornerRadius(radius.toPx() + outset),
                        style = Stroke(stroke),
                    )
                }
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = containerColor,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = focusedContainerColor,
            focusedContentColor = ConstellarrColors.Foreground,
            pressedContainerColor = focusedContainerColor,
            pressedContentColor = ConstellarrColors.Foreground,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 0.98f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            content(focused)
        }
    }
}

/** A solid card that stands in for missing artwork: the title on a dark tile, never a stretched image. */
@Composable
fun MarqueeTitleCard(
    title: String,
    modifier: Modifier = Modifier,
    kind: MediaKind = MediaKind.Movie,
    compact: Boolean = false,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(kind.hueColor().copy(alpha = 0.22f), ConstellarrColors.Raised),
                ),
            )
            .padding(if (compact) 8.dp else 12.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text = title,
            style = (if (compact) Marquee.Caption else Marquee.RowTitle).copy(color = ConstellarrColors.Foreground),
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Marquee progress bar: orange on a translucent track. */
@Composable
fun MarqueeProgress(
    fraction: Float,
    modifier: Modifier = Modifier,
    height: Dp = 3.dp,
    color: Color = ConstellarrColors.Signal,
) {
    val clamped = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    Box(
        modifier = modifier
            .height(height)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.28f)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(clamped)
                .background(color),
        )
    }
}

@Composable
private fun CheckBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(ConstellarrColors.Background.copy(alpha = 0.82f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Check, contentDescription = "Watched", tint = ConstellarrColors.Foreground, modifier = Modifier.size(11.dp))
    }
}

/** A portrait poster card. [showCaption] reveals the title under the focused poster without moving anything. */
@Composable
fun MarqueePosterCard(
    title: String,
    poster: ArtworkRequest?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    kind: MediaKind = MediaKind.Movie,
    width: Dp = Marquee.PosterWidth,
    height: Dp = Marquee.PosterHeight,
    watched: Boolean = false,
    progress: Float? = null,
    badge: String? = null,
    status: StatusModel? = null,
    showCaption: Boolean = false,
    onFocused: () -> Unit = {},
    onMenu: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier = Modifier.width(width)) {
        MarqueeCardFrame(
            onClick = onClick,
            onLongClick = onMenu,
            onFocusChange = {
                focused = it
                if (it) onFocused()
            },
            radius = 5.dp,
            focusScale = 1.07f,
            modifier = modifier.size(width, height),
        ) {
            ConstellarrImage(
                request = poster,
                contentDescription = title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                error = { MarqueeTitleCard(title = title, kind = kind, compact = true) },
            )
            if (watched) CheckBadge(Modifier.align(Alignment.TopEnd).padding(5.dp))
            if (badge != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(ConstellarrColors.Background.copy(alpha = 0.86f))
                        .padding(horizontal = 5.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, tint = ConstellarrColors.Foreground, modifier = Modifier.size(9.dp))
                    Text(badge, style = Marquee.SubCaption.copy(color = ConstellarrColors.Foreground, fontWeight = FontWeight.SemiBold), maxLines = 1)
                }
            } else if (status != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(ConstellarrColors.Background.copy(alpha = 0.86f))
                        .padding(horizontal = 5.dp, vertical = 4.dp),
                ) {
                    Text(
                        status.label,
                        style = Marquee.SubCaption.copy(color = status.tone.color(), fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (progress != null && progress > 0f) {
                MarqueeProgress(
                    fraction = progress,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                )
            }
        }
        if (showCaption) {
            Column(
                modifier = Modifier
                    .padding(top = 7.dp)
                    .height(30.dp)
                    .graphicsLayer { alpha = if (focused) 1f else 0f },
            ) {
                Text(title, style = Marquee.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, style = Marquee.SubCaption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** A 16:9 card for Continue watching, downloads and episodes. */
@Composable
fun MarqueeLandscapeCard(
    title: String,
    image: ArtworkRequest?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fallbackPoster: ArtworkRequest? = null,
    kind: MediaKind = MediaKind.Movie,
    width: Dp = Marquee.LandscapeWidth,
    height: Dp = Marquee.LandscapeHeight,
    progress: Float? = null,
    tag: String? = null,
    watched: Boolean = false,
    dimmed: Boolean = false,
    overlay: (@Composable BoxScope.() -> Unit)? = null,
    onFocused: () -> Unit = {},
    onMenu: (() -> Unit)? = null,
) {
    MarqueeCardFrame(
        onClick = onClick,
        onLongClick = onMenu,
        onFocusChange = { if (it) onFocused() },
        radius = 6.dp,
        focusScale = 1.05f,
        modifier = modifier.size(width, height),
    ) { focused ->
        val fallback: @Composable () -> Unit = {
            LandscapeFallback(title = title, poster = fallbackPoster, kind = kind)
        }
        if (image != null) {
            ConstellarrImage(
                request = image,
                contentDescription = title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alpha = if (dimmed) (if (focused) 0.8f else 0.55f) else 1f,
                error = fallback,
            )
        } else {
            fallback()
        }
        if (overlay != null) overlay()
        if (tag != null) {
            Text(
                text = tag,
                style = Marquee.SubCaption.copy(color = ConstellarrColors.Foreground, fontWeight = FontWeight.SemiBold, fontSize = 9.sp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(ConstellarrColors.Background.copy(alpha = 0.82f))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
        if (watched) CheckBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
        if (progress != null && progress > 0f) {
            MarqueeProgress(
                fraction = progress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun LandscapeFallback(title: String, poster: ArtworkRequest?, kind: MediaKind) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(listOf(kind.hueColor().copy(alpha = 0.2f), ConstellarrColors.Raised)),
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (poster != null) {
            ConstellarrImage(
                request = poster,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxHeight()
                    .width(78.dp),
                contentScale = ContentScale.Crop,
            )
        }
        Text(
            text = title,
            style = Marquee.RowTitle,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        )
    }
}

/** The last tile in a row, leading to the full list. */
@Composable
fun MarqueeSeeAllTile(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Marquee.PosterWidth,
    height: Dp = Marquee.PosterHeight,
    onFocused: () -> Unit = {},
) {
    MarqueeCardFrame(
        onClick = onClick,
        onFocusChange = { if (it) onFocused() },
        radius = 5.dp,
        focusScale = 1.07f,
        focusedContainerColor = ConstellarrColors.Foreground,
        ring = true,
        modifier = modifier.size(width, height),
    ) { focused ->
        val color = if (focused) ConstellarrColors.Background else Marquee.Meta
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.GridView, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
            Text(label, style = Marquee.ButtonText.copy(color = color, fontSize = 12.sp), maxLines = 2)
        }
    }
}

/** Row title with an optional remote hint on the right ("OK Play  ☰ More options"). */
@Composable
fun MarqueeRowHeader(
    title: String,
    modifier: Modifier = Modifier,
    hints: List<Pair<String, String>> = emptyList(),
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Marquee.Edge),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = Marquee.RowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        hints.forEach { (key, label) -> KeyHint(key, label) }
    }
}

@Composable
fun KeyHint(key: String, label: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = key,
            style = Marquee.SubCaption.copy(color = ConstellarrColors.Foreground, fontWeight = FontWeight.SemiBold, fontSize = 8.sp),
            modifier = Modifier
                .border(1.dp, ConstellarrColors.Foreground.copy(alpha = 0.4f), RoundedCornerShape(3.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
        Text(label, style = Marquee.SubCaption.copy(color = Marquee.Muted, fontSize = 10.sp))
    }
}

/** A row of cards with per-row focus memory and the Marquee spacing. */
@Composable
fun MarqueeRow(
    title: String?,
    modifier: Modifier = Modifier,
    hints: List<Pair<String, String>> = emptyList(),
    state: LazyListState = rememberLazyListState(),
    gap: Dp = Marquee.CardGap,
    focusRequester: FocusRequester? = null,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth().padding(top = 11.dp)) {
        if (title != null) MarqueeRowHeader(title = title, hints = hints, modifier = Modifier.padding(bottom = 3.dp))
        TvFocusLazyRow(
            state = state,
            contentPadding = PaddingValues(start = Marquee.Edge, end = Marquee.Edge, top = 8.dp, bottom = 15.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
            content = content,
        )
    }
}

/** Marquee button: translucent at rest, white when focused. */
@Composable
fun MarqueeButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    done: Boolean = false,
    enabled: Boolean = true,
    destructive: Boolean = false,
    height: Dp = 37.dp,
) {
    val shape = RoundedCornerShape(7.dp)
    val restContainer = when {
        done -> ConstellarrColors.Success.copy(alpha = 0.16f)
        destructive -> ConstellarrColors.Destructive.copy(alpha = 0.16f)
        else -> Marquee.Glass
    }
    val restContent = when {
        done -> ConstellarrColors.Success
        destructive -> ConstellarrColors.Destructive
        else -> ConstellarrColors.Foreground
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(height),
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = restContainer,
            contentColor = restContent,
            focusedContainerColor = ConstellarrColors.Foreground,
            focusedContentColor = ConstellarrColors.Background,
            pressedContainerColor = ConstellarrColors.Foreground.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.Background,
            disabledContainerColor = Marquee.GlassSoft,
            disabledContentColor = ConstellarrColors.Foreground.copy(alpha = 0.4f),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f, pressedScale = 0.98f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = if (label.isEmpty()) 0.dp else 17.dp)
                .then(if (label.isEmpty()) Modifier.width(height) else Modifier),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = label.ifEmpty { null }, modifier = Modifier.size(15.dp))
            }
            if (label.isNotEmpty()) {
                Text(label, style = Marquee.ButtonText, maxLines = 1)
            }
        }
    }
}

/** A square icon-only Marquee button, such as the "More" button on title pages. */
@Composable
fun MarqueeIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 37.dp,
) {
    val shape = RoundedCornerShape(7.dp)
    Surface(
        onClick = onClick,
        modifier = modifier.size(size),
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Marquee.Glass,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Foreground,
            focusedContentColor = ConstellarrColors.Background,
            pressedContainerColor = ConstellarrColors.Foreground.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.Background,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f, pressedScale = 0.98f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(17.dp))
        }
    }
}

/**
 * A text tab: underlined when selected, a white pill when focused. Used by the top bar, season
 * tabs and library filters, so "selected" and "focused" never look the same.
 */
@Composable
fun MarqueeTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    count: Int? = null,
    icon: ImageVector? = null,
    contentDescription: String? = null,
    badge: Boolean = false,
    onFocused: () -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .drawBehind {
                if (selected && !focused) {
                    val h = 1.5.dp.toPx()
                    drawRect(Color(0xFFF5F5F7), topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
                }
            },
        shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = if (selected) ConstellarrColors.Foreground else ConstellarrColors.Foreground.copy(alpha = 0.7f),
            focusedContainerColor = ConstellarrColors.Foreground,
            focusedContentColor = ConstellarrColors.Background,
            pressedContainerColor = ConstellarrColors.Foreground.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.Background,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 0.98f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (label.isEmpty()) 9.dp else 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(15.dp))
            if (label.isNotEmpty()) {
                Text(label, style = Marquee.ButtonText.copy(fontSize = 12.5.sp), maxLines = 1)
            }
            if (count != null) {
                Text(
                    count.toString(),
                    style = Marquee.ButtonText.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    modifier = Modifier.graphicsLayer { alpha = 0.6f },
                )
            }
            if (badge) {
                Box(
                    Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(ConstellarrColors.Signal),
                )
            }
        }
    }
}

/** A rounded filter pill that opens a sheet, such as "All genres" or the sort order. */
@Composable
fun MarqueePill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(29.dp),
        shape = ClickableSurfaceDefaults.shape(shape = CircleShape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Marquee.GlassSoft,
            contentColor = ConstellarrColors.Foreground,
            focusedContainerColor = ConstellarrColors.Foreground,
            focusedContentColor = ConstellarrColors.Background,
            pressedContainerColor = ConstellarrColors.Foreground.copy(alpha = 0.85f),
            pressedContentColor = ConstellarrColors.Background,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 0.98f),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = Glow.None),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(12.dp))
            Text(label, style = Marquee.ButtonText.copy(fontSize = 11.5.sp), maxLines = 1)
            if (trailingIcon != null) Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(12.dp))
        }
    }
}

@Immutable
data class HeroArt(
    val backdrop: ArtworkRequest? = null,
    val poster: ArtworkRequest? = null,
)

/**
 * Raises a TMDB proxy backdrop to a size that holds up full-screen on a 1080p panel. The ambient
 * backdrop sits under a heavy scrim, so 1280 px wide is plenty.
 */
fun heroBackdropSrc(src: String?): String? {
    val trimmed = src?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return trimmed.replace(Regex("/w(300|500|780)/"), "/w1280/")
}

private class BackdropLayer(val id: Int, val art: HeroArt) {
    val alpha = Animatable(0f)
}

/**
 * The full-bleed ambient backdrop behind Marquee screens. A new image fades in over the previous
 * one only once it has loaded, so moving between cards never flashes black. A title without a
 * backdrop shows its poster, crisp and unstretched, on the right.
 */
@Composable
fun MarqueeBackdrop(
    art: HeroArt?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val loader = remember(context) { ArtworkImageLoader.get(context) }
    val layers = remember { mutableStateListOf<BackdropLayer>() }
    var nextId by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val target = art?.takeIf { it.backdrop != null || it.poster != null }

    LaunchedEffect(target) {
        val top = layers.lastOrNull()
        if (target == null) {
            layers.toList().forEach { layer -> launch { layer.alpha.animateTo(0f, tween(350)) } }
            return@LaunchedEffect
        }
        if (top != null && top.art == target) {
            if (top.alpha.value < 1f) top.alpha.animateTo(1f, tween(350))
            return@LaunchedEffect
        }
        // Keep only the most visible layer under the incoming one, so quick moves never flash black.
        val keep = layers.maxByOrNull { it.alpha.value }
        layers.removeAll { it !== keep }
        layers.add(BackdropLayer(nextId++, target))
    }

    Box(modifier = modifier.fillMaxSize().background(ConstellarrColors.Background)) {
        layers.forEach { layer ->
            androidx.compose.runtime.key(layer.id) {
                val request = layer.art.backdrop ?: layer.art.poster
                val isPoster = layer.art.backdrop == null
                val imageRequest = remember(context, request) {
                    ImageRequest.Builder(context)
                        .data(request?.uri)
                        .size(CoilSize(if (isPoster) 400 else 1280, if (isPoster) 600 else 720))
                        .apply {
                            val headers = request?.headers.orEmpty()
                            if (headers.isNotEmpty()) {
                                httpHeaders(NetworkHeaders.Builder().apply { headers.forEach { (k, v) -> set(k, v) } }.build())
                            }
                        }
                        .build()
                }
                val onLoaded: () -> Unit = {
                    scope.launch {
                        layer.alpha.animateTo(1f, tween(450))
                        val index = layers.indexOf(layer)
                        if (index > 0) repeat(index) { layers.removeAt(0) }
                    }
                }
                val onFailed: () -> Unit = {
                    layers.remove(layer)
                }
                if (isPoster) {
                    AsyncImage(
                        model = imageRequest,
                        imageLoader = loader,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        onSuccess = { onLoaded() },
                        onError = { onFailed() },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 55.dp, end = 75.dp)
                            .size(165.dp, 247.dp)
                            .graphicsLayer { alpha = layer.alpha.value }
                            .clip(RoundedCornerShape(7.dp)),
                    )
                } else {
                    AsyncImage(
                        model = imageRequest,
                        imageLoader = loader,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        onSuccess = { onLoaded() },
                        onError = { onFailed() },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = layer.alpha.value },
                    )
                }
            }
        }
        MarqueeScrim()
    }
}

/** The left and bottom scrims that keep hero text and rows readable over any backdrop. */
@Composable
fun MarqueeScrim(modifier: Modifier = Modifier, bottomStart: Float = 0.34f) {
    val bg = ConstellarrColors.Background
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.horizontalGradient(
                    0f to bg.copy(alpha = 0.94f),
                    0.34f to bg.copy(alpha = 0.72f),
                    0.68f to bg.copy(alpha = 0.1f),
                    1f to bg.copy(alpha = 0f),
                ),
            )
            .background(
                Brush.verticalGradient(
                    0f to bg.copy(alpha = 0f),
                    bottomStart to bg.copy(alpha = 0f),
                    0.6f to bg.copy(alpha = 0.9f),
                    1f to bg,
                ),
            )
            .background(
                Brush.verticalGradient(
                    0f to bg.copy(alpha = 0.75f),
                    0.16f to bg.copy(alpha = 0f),
                ),
            ),
    )
}

@Composable
private fun MetaDot() {
    Text("·", style = Marquee.MetaText)
}

/** "2023 · 2h 11m · PG-13 · Drama, Thriller · ★ 7.8  4K  Dolby Atmos" */
@Composable
fun MarqueeMetaLine(
    parts: List<String>,
    modifier: Modifier = Modifier,
    rating: Double? = null,
    chips: List<String> = emptyList(),
) {
    val visible = parts.filter { it.isNotBlank() }
    if (visible.isEmpty() && rating == null && chips.isEmpty()) return
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        visible.forEachIndexed { index, part ->
            if (index > 0) MetaDot()
            Text(part, style = Marquee.MetaText, maxLines = 1)
        }
        if (rating != null && rating > 0.0) {
            if (visible.isNotEmpty()) MetaDot()
            Icon(Icons.Rounded.Star, contentDescription = "Rating", tint = Marquee.Meta, modifier = Modifier.size(11.dp))
            Text(String.format(Locale.US, "%.1f", rating), style = Marquee.MetaText.copy(fontFeatureSettings = "tnum"))
        }
        chips.forEach { chip ->
            Text(
                text = chip,
                style = Marquee.MetaText.copy(fontSize = 9.5.sp, lineHeight = 12.sp, fontWeight = FontWeight.SemiBold, color = ConstellarrColors.Foreground),
                modifier = Modifier
                    .border(0.75.dp, ConstellarrColors.Foreground.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
                    .padding(horizontal = 4.5.dp, vertical = 1.dp),
            )
        }
    }
}

/**
 * The hero copy block: a logo (or the title in large type when there is none), the meta line,
 * an optional context line, and up to [synopsisLines] lines of synopsis.
 */
@Composable
fun MarqueeHeroInfo(
    title: String,
    logo: ArtworkRequest?,
    modifier: Modifier = Modifier,
    meta: List<String> = emptyList(),
    rating: Double? = null,
    chips: List<String> = emptyList(),
    synopsis: String? = null,
    synopsisLines: Int = 3,
    logoMaxHeight: Dp = 90.dp,
    context: (@Composable ColumnScope.() -> Unit)? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(modifier = modifier.widthIn(max = 500.dp)) {
        val titleText: @Composable () -> Unit = {
            Text(title, style = Marquee.HeroTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (logo != null) {
            ConstellarrImage(
                request = logo,
                contentDescription = title,
                modifier = Modifier.size(width = 280.dp, height = logoMaxHeight),
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart,
                error = { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) { titleText() } },
            )
        } else {
            titleText()
        }
        MarqueeMetaLine(parts = meta, rating = rating, chips = chips, modifier = Modifier.padding(top = 13.dp))
        if (context != null) {
            Column(modifier = Modifier.padding(top = 9.dp)) { context() }
        }
        if (!synopsis.isNullOrBlank()) {
            Text(
                text = synopsis,
                style = Marquee.PlotText,
                maxLines = synopsisLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .widthIn(max = 460.dp),
            )
        }
        if (actions != null) {
            Column(modifier = Modifier.padding(top = 17.dp)) { actions() }
        }
    }
}

/** A progress line for hero blocks: "▬▬▬▬──  42m left · ends 22:15". */
@Composable
fun MarqueeProgressLine(fraction: Float, label: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        MarqueeProgress(fraction = fraction, modifier = Modifier.width(150.dp), height = 4.dp)
        Text(label, style = Marquee.ContextText.copy(fontWeight = FontWeight.Medium, color = Marquee.Meta, fontFeatureSettings = "tnum"))
    }
}

/** A circular cast photo with initials when there is no photo. */
@Composable
fun MarqueePersonCard(
    name: String,
    role: String,
    photo: ArtworkRequest?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onFocused: () -> Unit = {},
) {
    val initials = remember(name) {
        name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2)
            .joinToString("") { it.first().uppercase() }.ifEmpty { "?" }
    }
    Column(
        modifier = Modifier.width(90.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MarqueeCardFrame(
            onClick = onClick,
            onFocusChange = { if (it) onFocused() },
            radius = 37.5.dp,
            focusScale = 1.07f,
            containerColor = ConstellarrColors.Accent,
            modifier = modifier.size(75.dp),
        ) {
            ConstellarrImage(
                request = photo,
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                error = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(initials, style = Marquee.HeroTitle.copy(fontSize = 22.sp, lineHeight = 24.sp, color = Marquee.Muted))
                    }
                },
            )
        }
        Text(
            name,
            style = Marquee.Caption.copy(fontSize = 10.5.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 7.dp),
        )
        if (role.isNotBlank()) {
            Text(role, style = Marquee.SubCaption.copy(fontSize = 9.sp, color = Marquee.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A focusable fact tile for the Details row ("Video", "3840 × 2160 · HEVC · HDR10"). */
@Composable
fun MarqueeFactCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    MarqueeCardFrame(
        onClick = {},
        radius = 7.dp,
        focusScale = 1.03f,
        containerColor = ConstellarrColors.Card,
        focusedContainerColor = ConstellarrColors.Foreground,
        ring = false,
        modifier = modifier
            .width(165.dp)
            .height(78.dp),
    ) { focused ->
        Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp)) {
            Text(
                label,
                style = Marquee.SubCaption.copy(fontSize = 9.5.sp, color = if (focused) Marquee.OnLight else Marquee.Faint),
                modifier = Modifier.padding(bottom = 5.dp),
            )
            Text(
                value,
                style = Marquee.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp, color = if (focused) ConstellarrColors.Background else ConstellarrColors.Foreground),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
