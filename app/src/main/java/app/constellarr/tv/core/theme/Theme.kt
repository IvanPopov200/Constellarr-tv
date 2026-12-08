package app.constellarr.tv.core.theme

import androidx.compose.material3.LocalContentColor as M3LocalContentColor
import androidx.compose.material3.MaterialTheme as M3Theme
import androidx.compose.material3.darkColorScheme as m3DarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

private val TvDarkColorScheme = darkColorScheme(
    primary = ConstellarrColors.Primary,
    onPrimary = ConstellarrColors.PrimaryForeground,
    secondary = ConstellarrColors.Secondary,
    onSecondary = ConstellarrColors.Foreground,
    tertiary = ConstellarrColors.Signal,
    onTertiary = ConstellarrColors.PrimaryForeground,
    background = ConstellarrColors.Background,
    onBackground = ConstellarrColors.Foreground,
    surface = ConstellarrColors.Card,
    onSurface = ConstellarrColors.Foreground,
    surfaceVariant = ConstellarrColors.Raised,
    onSurfaceVariant = ConstellarrColors.MutedForeground,
    error = ConstellarrColors.Destructive,
    onError = ConstellarrColors.Foreground,
    border = ConstellarrColors.BorderStrong,
    borderVariant = ConstellarrColors.Border,
)

private val M3DarkColorScheme = m3DarkColorScheme(
    primary = ConstellarrColors.Primary,
    onPrimary = ConstellarrColors.PrimaryForeground,
    secondary = ConstellarrColors.Secondary,
    onSecondary = ConstellarrColors.Foreground,
    tertiary = ConstellarrColors.Signal,
    onTertiary = ConstellarrColors.PrimaryForeground,
    background = ConstellarrColors.Background,
    onBackground = ConstellarrColors.Foreground,
    surface = ConstellarrColors.Card,
    onSurface = ConstellarrColors.Foreground,
    surfaceVariant = ConstellarrColors.Raised,
    onSurfaceVariant = ConstellarrColors.MutedForeground,
    error = ConstellarrColors.Destructive,
    onError = ConstellarrColors.Foreground,
    outline = ConstellarrColors.BorderStrong,
    outlineVariant = ConstellarrColors.Border,
)

@Composable
fun ConstellarrTvTheme(content: @Composable () -> Unit) {
    M3Theme(colorScheme = M3DarkColorScheme) {
        MaterialTheme(colorScheme = TvDarkColorScheme) {
            CompositionLocalProvider(
                M3LocalContentColor provides ConstellarrColors.Foreground,
                content = content,
            )
        }
    }
}
