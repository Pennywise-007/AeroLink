package com.aerolink.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object AeroColors {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF101012)
    val SurfaceElevated = Color(0xFF18181C)
    val Hairline = Color(0xFF26262B)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFF8E8E93)
    val TextTertiary = Color(0xFF5A5A60)
    val SuccessGreen = Color(0xFF30D158)
    val WarningAmber = Color(0xFFFFD60A)
    val ErrorRed = Color(0xFFFF453A)
}

private val AeroColorScheme = darkColorScheme(
    primary = AeroColors.TextPrimary,
    onPrimary = AeroColors.Black,
    secondary = AeroColors.SuccessGreen,
    onSecondary = AeroColors.Black,
    background = AeroColors.Black,
    onBackground = AeroColors.TextPrimary,
    surface = AeroColors.Surface,
    onSurface = AeroColors.TextPrimary,
    surfaceVariant = AeroColors.SurfaceElevated,
    onSurfaceVariant = AeroColors.TextSecondary,
    outline = AeroColors.Hairline,
    error = AeroColors.ErrorRed,
    onError = AeroColors.Black,
)

private val AeroTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.6.sp,
        color = AeroColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = (-0.2).sp,
        color = AeroColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 20.sp,
        color = AeroColors.TextSecondary,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.6.sp,
        color = AeroColors.TextSecondary,
    ),
)

@Composable
fun AeroLinkTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AeroColorScheme,
        typography = AeroTypography,
        content = content,
    )
}
