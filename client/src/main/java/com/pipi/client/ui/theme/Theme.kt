package com.pipi.client.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object PipiColors {
    val Background = Color(0xFF0E1014)
    val Surface = Color(0xFF151821)
    val SurfaceHigh = Color(0xFF1C2029)
    val SurfaceHigher = Color(0xFF242936)
    val Outline = Color(0xFF2A2F3A)
    val Primary = Color(0xFF7C9CFF)
    val OnPrimary = Color(0xFF0B1020)
    val PrimaryContainer = Color(0xFF2B3A6E)
    val OnPrimaryContainer = Color(0xFFE3E9FF)
    val Secondary = Color(0xFF4ADE80)
    val Error = Color(0xFFF87171)
    val Text = Color(0xFFE6E8EE)
    val Muted = Color(0xFF8B93A7)
    val Online = Color(0xFF4ADE80)
    val Offline = Color(0xFF4B5263)
    val MyBubble = Color(0xFF3550A8)
    val TheirBubble = Color(0xFF232836)
}

private val DarkScheme = darkColorScheme(
    primary = PipiColors.Primary,
    onPrimary = PipiColors.OnPrimary,
    primaryContainer = PipiColors.PrimaryContainer,
    onPrimaryContainer = PipiColors.OnPrimaryContainer,
    secondary = PipiColors.Secondary,
    onSecondary = PipiColors.OnPrimary,
    background = PipiColors.Background,
    onBackground = PipiColors.Text,
    surface = PipiColors.Surface,
    onSurface = PipiColors.Text,
    surfaceVariant = PipiColors.SurfaceHigh,
    onSurfaceVariant = PipiColors.Muted,
    surfaceContainer = PipiColors.SurfaceHigh,
    surfaceContainerHigh = PipiColors.SurfaceHigher,
    surfaceContainerHighest = PipiColors.SurfaceHigher,
    surfaceContainerLow = PipiColors.Surface,
    outline = PipiColors.Outline,
    outlineVariant = PipiColors.Outline,
    error = PipiColors.Error,
    onError = PipiColors.OnPrimary,
)

private val PipiTypography = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
)

private val PipiShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun PipiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        typography = PipiTypography,
        shapes = PipiShapes,
        content = content,
    )
}
