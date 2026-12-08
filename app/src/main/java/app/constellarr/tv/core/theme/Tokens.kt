package app.constellarr.tv.core.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Mirrors Constellarr/docs/DESIGN.md and Constellarr-mobile/src/theme/tokens.ts.
object ConstellarrColors {
    val Background = Color(0xFF0A0A0B)
    val Card = Color(0xFF141416)
    val Raised = Color(0xFF1C1C1E)
    val Inset = Color(0xFF0E0E10)
    val Secondary = Color(0xFF232325)
    val Accent = Color(0xFF2C2C2E)

    val Foreground = Color(0xFFF5F5F7)
    val MutedForeground = Color(0xFFA1A1A6)
    val FaintForeground = Color(0xFF8E8E93)

    val Primary = Color(0xFFF5F5F7)
    val PrimaryForeground = Color(0xFF0A0A0B)

    val Signal = Color(0xFFFF9F0A)
    val Destructive = Color(0xFFFF453A)
    val Success = Color(0xFF30D158)
    val Info = Color(0xFF64D2FF)

    val Border = Color(0x14FFFFFF)
    val BorderStrong = Color(0x24FFFFFF)
    val Input = Color(0x1FFFFFFF)

    val HueMovies = Color(0xFFFFD60A)
    val HueTv = Color(0xFF64D2FF)
    val HueMusic = Color(0xFF30D158)
    val HueSubtitles = Color(0xFFBF5AF2)

    val GlassBackground = Color(0xBD0A0A0B)
    val GlassBorder = Color(0x29FFFFFF)
}

object ConstellarrSpace {
    val Xs = 4.dp
    val Sm = 8.dp
    val Md = 12.dp
    val Lg = 16.dp
    val Xl = 24.dp
    val Xxl = 32.dp
    val OverscanHorizontal = 48.dp
    val OverscanVertical = 28.dp
}

object ConstellarrRadius {
    val Sm = 5.dp
    val Md = 8.dp
    val Lg = 10.dp
    val Xl = 14.dp
    val Xxl = 18.dp
    val Full = 999.dp
}

object ConstellarrType {
    private val sans = FontFamily.SansSerif

    val HeroTitle = TextStyle(
        fontFamily = sans,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.8).sp,
        color = ConstellarrColors.Foreground,
    )
    val PageTitle = TextStyle(
        fontFamily = sans,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
        color = ConstellarrColors.Foreground,
    )
    val MediaTitle = TextStyle(
        fontFamily = sans,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
        color = ConstellarrColors.Foreground,
    )
    val Heading = TextStyle(
        fontFamily = sans,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.25).sp,
        color = ConstellarrColors.Foreground,
    )
    val Section = TextStyle(
        fontFamily = sans,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.15).sp,
        color = ConstellarrColors.Foreground,
    )
    val Body = TextStyle(
        fontFamily = sans,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = ConstellarrColors.Foreground,
    )
    val Label = TextStyle(
        fontFamily = sans,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        color = ConstellarrColors.Foreground,
    )
    val Caption = TextStyle(
        fontFamily = sans,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        color = ConstellarrColors.MutedForeground,
    )
    val Figures = TextStyle(
        fontFamily = sans,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
        color = ConstellarrColors.MutedForeground,
    )
}
