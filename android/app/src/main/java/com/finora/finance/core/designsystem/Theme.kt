package com.finora.finance.core.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * FINORA Earthy Luxury Finance design tokens.
 * Confirmed brand anchors:
 * - Noir de Vigne: #111A19
 * - Emerald Green: #284139
 * - Wasabi: #809076
 * - Creased Khaki: hex TBD (belum dikonfirmasi di dokumentasi; tidak dikarang).
 */
object FinoraTokens {
    val NoirDeVigne = Color(0xFF111A19)
    val EmeraldGreen = Color(0xFF284139)
    val Wasabi = Color(0xFF809076)

    // Tonal surfaces derived from confirmed brand anchors (dark mode)
    val DarkSurface = Color(0xFF172321)
    val DarkSurfaceElevated = Color(0xFF20302C)
    val DarkOutline = Color(0xFF334742)
    val DarkTextPrimary = Color(0xFFEFF3F0)
    val DarkTextMuted = Color(0xFFA7B5AB)

    // Tonal surfaces derived from confirmed brand anchors (light mode)
    val LightCanvas = Color(0xFFF6F7F5)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceElevated = Color(0xFFEBF0EC)
    val LightOutline = Color(0xFFC3CEC7)
    val LightTextPrimary = NoirDeVigne
    val LightTextMuted = Color(0xFF475752)
    val LightSecondaryWasabi = Color(0xFF4F5E47)

    // Semantic financial & feedback colors
    val IncomeEmeraldDark = Color(0xFF52B788)
    val IncomeEmeraldLight = Color(0xFF1B6E4B)
    val ExpenseCoralDark = Color(0xFFE57373)
    val ExpenseCoralLight = Color(0xFFB8323A)
    val WarningAmberDark = Color(0xFFE0A458)
    val WarningAmberLight = Color(0xFF9A5B13)
    val TransferSkyDark = Color(0xFF68B0AB)
    val TransferSkyLight = Color(0xFF256D6A)
    val DisabledDark = Color(0xFF5D6B66)
    val DisabledLight = Color(0xFF96A39D)
}

@Immutable
data class FinoraSemanticColors(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val onBackground: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val primary: Color,
    val onPrimary: Color,
    val secondary: Color,
    val onSecondary: Color,
    val outline: Color,
    val success: Color,
    val onSuccess: Color,
    val warning: Color,
    val onWarning: Color,
    val error: Color,
    val onError: Color,
    val income: Color,
    val expense: Color,
    val transfer: Color,
    val disabled: Color
)

private val FinoraDarkSemanticColors = FinoraSemanticColors(
    background = FinoraTokens.NoirDeVigne,
    surface = FinoraTokens.DarkSurface,
    surfaceVariant = FinoraTokens.DarkSurfaceElevated,
    onBackground = FinoraTokens.DarkTextPrimary,
    onSurface = FinoraTokens.DarkTextPrimary,
    onSurfaceVariant = FinoraTokens.DarkTextMuted,
    primary = FinoraTokens.EmeraldGreen,
    onPrimary = Color(0xFFF4F7F4),
    secondary = FinoraTokens.Wasabi,
    onSecondary = FinoraTokens.NoirDeVigne,
    outline = FinoraTokens.DarkOutline,
    success = FinoraTokens.IncomeEmeraldDark,
    onSuccess = FinoraTokens.NoirDeVigne,
    warning = FinoraTokens.WarningAmberDark,
    onWarning = FinoraTokens.NoirDeVigne,
    error = FinoraTokens.ExpenseCoralDark,
    onError = FinoraTokens.NoirDeVigne,
    income = FinoraTokens.IncomeEmeraldDark,
    expense = FinoraTokens.ExpenseCoralDark,
    transfer = FinoraTokens.TransferSkyDark,
    disabled = FinoraTokens.DisabledDark
)

private val FinoraLightSemanticColors = FinoraSemanticColors(
    background = FinoraTokens.LightCanvas,
    surface = FinoraTokens.LightSurface,
    surfaceVariant = FinoraTokens.LightSurfaceElevated,
    onBackground = FinoraTokens.LightTextPrimary,
    onSurface = FinoraTokens.LightTextPrimary,
    onSurfaceVariant = FinoraTokens.LightTextMuted,
    primary = FinoraTokens.EmeraldGreen,
    onPrimary = Color.White,
    secondary = FinoraTokens.LightSecondaryWasabi,
    onSecondary = Color.White,
    outline = FinoraTokens.LightOutline,
    success = FinoraTokens.IncomeEmeraldLight,
    onSuccess = Color.White,
    warning = FinoraTokens.WarningAmberLight,
    onWarning = Color.White,
    error = FinoraTokens.ExpenseCoralLight,
    onError = Color.White,
    income = FinoraTokens.IncomeEmeraldLight,
    expense = FinoraTokens.ExpenseCoralLight,
    transfer = FinoraTokens.TransferSkyLight,
    disabled = FinoraTokens.DisabledLight
)

val LocalFinoraColors = staticCompositionLocalOf { FinoraDarkSemanticColors }

object FinoraSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val section = 32.dp
}

val FinoraShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

private val FinoraDarkScheme = darkColorScheme(
    primary = FinoraDarkSemanticColors.primary,
    onPrimary = FinoraDarkSemanticColors.onPrimary,
    primaryContainer = FinoraTokens.DarkSurfaceElevated,
    onPrimaryContainer = FinoraTokens.DarkTextPrimary,
    secondary = FinoraDarkSemanticColors.secondary,
    onSecondary = FinoraDarkSemanticColors.onSecondary,
    background = FinoraDarkSemanticColors.background,
    onBackground = FinoraDarkSemanticColors.onBackground,
    surface = FinoraDarkSemanticColors.surface,
    onSurface = FinoraDarkSemanticColors.onSurface,
    surfaceVariant = FinoraDarkSemanticColors.surfaceVariant,
    onSurfaceVariant = FinoraDarkSemanticColors.onSurfaceVariant,
    outline = FinoraDarkSemanticColors.outline,
    outlineVariant = FinoraDarkSemanticColors.outline,
    error = FinoraDarkSemanticColors.error,
    onError = FinoraDarkSemanticColors.onError
)

private val FinoraLightScheme = lightColorScheme(
    primary = FinoraLightSemanticColors.primary,
    onPrimary = FinoraLightSemanticColors.onPrimary,
    primaryContainer = FinoraTokens.LightSurfaceElevated,
    onPrimaryContainer = FinoraTokens.EmeraldGreen,
    secondary = FinoraLightSemanticColors.secondary,
    onSecondary = FinoraLightSemanticColors.onSecondary,
    background = FinoraLightSemanticColors.background,
    onBackground = FinoraLightSemanticColors.onBackground,
    surface = FinoraLightSemanticColors.surface,
    onSurface = FinoraLightSemanticColors.onSurface,
    surfaceVariant = FinoraLightSemanticColors.surfaceVariant,
    onSurfaceVariant = FinoraLightSemanticColors.onSurfaceVariant,
    outline = FinoraLightSemanticColors.outline,
    outlineVariant = FinoraLightSemanticColors.outline,
    error = FinoraLightSemanticColors.error,
    onError = FinoraLightSemanticColors.onError
)

val FinoraTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 30.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum"
    ),
    headlineLarge = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold
    ),
    headlineMedium = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold
    ),
    titleLarge = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium
    )
)

fun TextStyle.tabularNumeric(): TextStyle = copy(fontFeatureSettings = "tnum")

object FinoraTheme {
    val colors: FinoraSemanticColors
        @Composable
        @ReadOnlyComposable
        get() = LocalFinoraColors.current
}

internal fun semanticColorsFor(darkTheme: Boolean): FinoraSemanticColors =
    if (darkTheme) FinoraDarkSemanticColors else FinoraLightSemanticColors

@Composable
fun FinoraTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val semanticColors = semanticColorsFor(darkTheme)
    CompositionLocalProvider(LocalFinoraColors provides semanticColors) {
        MaterialTheme(
            colorScheme = if (darkTheme) FinoraDarkScheme else FinoraLightScheme,
            typography = FinoraTypography,
            shapes = FinoraShapes,
            content = content
        )
    }
}
