package com.finora.finance.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object FinoraTokens {
    val ObsidianCanvas = Color(0xFF07080F)
    val MidnightNavy = Color(0xFF0F1221)
    val DarkBlueViolet = Color(0xFF171B30)
    val VioletAccent = Color(0xFF7C5CFF)
    val IncomeEmerald = Color(0xFF10B981)
    val ExpenseCoral = Color(0xFFF43F5E)
    val WarningAmber = Color(0xFFF59E0B)
    val TransferSky = Color(0xFF38BDF8)
    val MutedLabelDark = Color(0xFF8B98B8)

    val LightCanvas = Color(0xFFF8FAFC)
    val LightSurface = Color(0xFFFFFFFF)
    val LightElevated = Color(0xFFF1F5F9)
    val LightViolet = Color(0xFF6D4AFF)
    val LightText = Color(0xFF0F172A)
}

private val FinoraDarkScheme = darkColorScheme(
    primary = FinoraTokens.VioletAccent,
    background = FinoraTokens.ObsidianCanvas,
    surface = FinoraTokens.MidnightNavy,
    surfaceVariant = FinoraTokens.DarkBlueViolet,
    onPrimary = Color.White,
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = FinoraTokens.MutedLabelDark,
    error = FinoraTokens.ExpenseCoral
)

private val FinoraLightScheme = lightColorScheme(
    primary = FinoraTokens.LightViolet,
    background = FinoraTokens.LightCanvas,
    surface = FinoraTokens.LightSurface,
    surfaceVariant = FinoraTokens.LightElevated,
    onPrimary = Color.White,
    onBackground = FinoraTokens.LightText,
    onSurface = FinoraTokens.LightText,
    onSurfaceVariant = Color(0xFF64748B),
    error = Color(0xFFE11D48)
)

private val FinoraTypography = Typography(
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium)
)

@Composable
fun FinoraTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) FinoraDarkScheme else FinoraLightScheme,
        typography = FinoraTypography,
        content = content
    )
}
