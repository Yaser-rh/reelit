package com.reelit.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object ReelitColors {
    val Background = Color(0xFF000000)
    val FeedRadialCenter = Color(0xFF16161C)
    val Orange = Color(0xFFFF4500)
    val OrangeHover = Color(0xFFFF5722)
    val OrangeGradientEnd = Color(0xFFFF6B33)
    val OrangeBadgeText = Color(0xFFFF6832)
    val OrangeBadgeBg = Color(0x33FF4500)
    val OrangeBadgeBorder = Color(0x73FF4500)
    val SubredditPillBg = Color(0xE6FF4500)
    val CreatorText = Color(0xFFFF6E40)

    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xB3FFFFFF)
    val TextMuted = Color(0x73FFFFFF)

    val GlassBg = Color(0xA612131A)
    val GlassButtonBg = Color(0xB316171F)
    val GlassBorder = Color(0x24FFFFFF)
    val MenuSurface = Color(0xEB12131A)
    val SheetSurface = Color(0xF5111218)
    val TextCardSurface = Color(0xE012131A)
    val OverlayScrim = Color(0xD10A0A0C)

    val StatusPending = Color(0xFFEAB308)
    val StatusConnected = Color(0xFF22C55E)
    val StatusConnectedText = Color(0xFF4ADE80)
    val StatusError = Color(0xFFEF4444)
    val StatusErrorText = Color(0xFFF87171)
    val ErrorTitle = Color(0xFFFF5252)

    val JoinedBg = Color(0x3822C55E)
    val JoinedBorder = Color(0xA622C55E)

    val NsfwText = Color(0xFFF87171)
    val NsfwBg = Color(0x33EF4444)
    val NsfwBorder = Color(0x66EF4444)

    val DownloadBlue = Color(0xFF38BDF8)
    val DownloadBlueBg = Color(0x2638BDF8)
    val SaveOrangeBg = Color(0x26FF4500)

    val ScrubberTrack = Color(0x38FFFFFF)
    val ScrubberBuffered = Color(0x59FFFFFF)
    val ScrubberTime = Color(0xC7FFFFFF)
    val GalleryDotInactive = Color(0x73FFFFFF)
}

private val ReelitDarkColorScheme = darkColorScheme(
    primary = ReelitColors.Orange,
    onPrimary = Color.White,
    secondary = ReelitColors.CreatorText,
    onSecondary = Color.White,
    background = ReelitColors.Background,
    onBackground = ReelitColors.TextPrimary,
    surface = ReelitColors.SheetSurface,
    onSurface = ReelitColors.TextPrimary,
    surfaceVariant = ReelitColors.GlassButtonBg,
    onSurfaceVariant = ReelitColors.TextSecondary,
    outline = ReelitColors.GlassBorder,
    error = ReelitColors.StatusError,
    onError = Color.White
)

@Composable
fun ReelitTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ReelitDarkColorScheme,
        content = content
    )
}
