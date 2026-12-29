package com.sipclient.amrsip.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Refined OLED-friendly dark palette for AMR SIP.
 * Intentional telephony hierarchy:
 * - Obsidian neutral canvas & elevated charcoal surfaces (no generic navy slop)
 * - Signal Emerald for voice calls & SIP readiness
 * - Tailscale Teal-Cyan for mesh network state
 * - Warm Amber for connecting/warnings/favorites
 * - Crisp Coral-Red for missed calls, mute-off, and hangup
 */
object AmrColors {
    val Canvas = Color(0xFF0A0B0D)
    val Bar = Color(0xFF111317)
    val Surface = Color(0xFF16191F)
    val SurfaceHigh = Color(0xFF1E222A)
    val SurfacePressed = Color(0xFF282D37)
    val Border = Color(0xFF262B35)
    val BorderStrong = Color(0xFF343B48)

    val Emerald = Color(0xFF22C55E)
    val EmeraldDeep = Color(0xFF15803D)
    val EmeraldSoft = Color(0xFF4ADE80)

    val Teal = Color(0xFF14B8A6)
    val TealSoft = Color(0xFF2DD4BF)

    val Amber = Color(0xFFF59E0B)
    val AmberSoft = Color(0xFFFBBF24)

    val Red = Color(0xFFEF4444)
    val RedDeep = Color(0xFFB91C1C)
    val RedSoft = Color(0xFFF87171)

    val TextPrimary = Color(0xFFF3F4F6)
    val TextSecondary = Color(0xFFA0A7B4)
    val TextTertiary = Color(0xFF6B7280)

    val AvatarPalette = listOf(
        Color(0xFF14B8A6), // Teal
        Color(0xFF22C55E), // Emerald
        Color(0xFFF59E0B), // Amber
        Color(0xFF0EA5E9), // Sky
        Color(0xFFEC4899), // Rose
        Color(0xFFEAB308), // Gold
        Color(0xFFF97316), // Orange
        Color(0xFF10B981)  // Mint
    )
}

private val AmrDarkColorScheme = darkColorScheme(
    primary = AmrColors.Emerald,
    onPrimary = Color(0xFF052E16),
    primaryContainer = Color(0xFF123320),
    onPrimaryContainer = AmrColors.EmeraldSoft,
    secondary = AmrColors.Teal,
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = Color(0xFF112E2D),
    onSecondaryContainer = AmrColors.TealSoft,
    tertiary = AmrColors.Amber,
    onTertiary = Color(0xFF451A03),
    background = AmrColors.Canvas,
    onBackground = AmrColors.TextPrimary,
    surface = AmrColors.Bar,
    onSurface = AmrColors.TextPrimary,
    surfaceVariant = AmrColors.Surface,
    onSurfaceVariant = AmrColors.TextSecondary,
    surfaceContainerLowest = AmrColors.Canvas,
    surfaceContainerLow = AmrColors.Bar,
    surfaceContainer = AmrColors.Surface,
    surfaceContainerHigh = AmrColors.SurfaceHigh,
    surfaceContainerHighest = AmrColors.SurfacePressed,
    outline = AmrColors.BorderStrong,
    outlineVariant = AmrColors.Border,
    error = AmrColors.Red,
    onError = Color.White,
    errorContainer = Color(0xFF3F1515),
    onErrorContainer = AmrColors.RedSoft
)

private val AmrTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.3).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp
    )
)

@Composable
fun AmrSipTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AmrDarkColorScheme,
        typography = AmrTypography,
        content = content
    )
}
