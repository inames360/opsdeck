package com.opsdeck.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        fun fromStored(value: String?): ThemeMode = entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: SYSTEM
    }
}

val LocalAppPalette = staticCompositionLocalOf { DarkAppPalette }

/** Theme-aware semantic colours; use these instead of raw Color values so both themes stay correct. */
object AppColors {
    val background: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.background
    val surface: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.surface
    val surfaceRaised: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.surfaceRaised
    val surfaceVariant: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.surfaceVariant
    val outline: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.outline
    val textPrimary: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.textPrimary
    val textSecondary: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.textSecondary
    val textMuted: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.textMuted
    val primary: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.primary
    val accent: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.accent
    val success: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.success
    val warning: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.warning
    val danger: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.danger
    val neutral: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.neutral
    val onStatus: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.onStatus
    val terminalBackground: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.terminalBackground
    val terminalSurface: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.terminalSurface
    val terminalText: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.terminalText
    val chartGrid: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.chartGrid
    val isDark: Boolean @Composable @ReadOnlyComposable get() = LocalAppPalette.current.isDark
}

private fun AppPalette.tint(color: Color, alpha: Float): Color = color.copy(alpha = alpha).compositeOver(surface)

private fun AppPalette.toColorScheme(): ColorScheme {
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary,
        onPrimary = onStatus,
        primaryContainer = tint(primary, if (isDark) 0.22f else 0.14f),
        onPrimaryContainer = if (isDark) textPrimary else Color(0xFF07344F),
        inversePrimary = if (isDark) LightAppPalette.primary else DarkAppPalette.primary,
        secondary = accent,
        onSecondary = onStatus,
        secondaryContainer = tint(primary, if (isDark) 0.18f else 0.12f),
        onSecondaryContainer = textPrimary,
        tertiary = success,
        onTertiary = onStatus,
        tertiaryContainer = tint(success, 0.16f),
        onTertiaryContainer = textPrimary,
        error = danger,
        onError = onStatus,
        errorContainer = tint(danger, 0.16f),
        onErrorContainer = textPrimary,
        background = background,
        onBackground = textPrimary,
        surface = surface,
        onSurface = textPrimary,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = textSecondary,
        surfaceTint = primary,
        inverseSurface = if (isDark) Color(0xFFE6EDF7) else Color(0xFF1E293B),
        inverseOnSurface = if (isDark) Color(0xFF0F172A) else Color(0xFFF1F5F9),
        // Material draws control edges (switches, text fields) with this; card hairlines use AppColors.outline
        outline = if (isDark) Color(0xFF6B7A92) else Color(0xFF74839A),
        outlineVariant = if (isDark) Color(0xFF223047) else Color(0xFFE2E8F0),
        scrim = Color(0xFF000000),
        surfaceBright = surfaceRaised,
        surfaceDim = background,
        surfaceContainerLowest = background,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceRaised,
        surfaceContainerHighest = surfaceVariant
    )
}

private val AppTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
        labelMedium = labelMedium.copy(fontWeight = FontWeight.Medium),
        labelSmall = labelSmall.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.25.sp)
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/**
 * Metric numerals use tabular figures (fixed-width digits, normal-width punctuation) so live values don't jitter,
 * without monospace's wide decimal points. [mono] is for identifiers, IPs and command output.
 */
object AppTextStyles {
    val metricLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp, fontFeatureSettings = "tnum")
    val metricMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)
}

/** 4dp spacing grid shared by all screens. */
object Spacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
}

@Composable
fun OpsDeckTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val palette = if (darkTheme) DarkAppPalette else LightAppPalette
    CompositionLocalProvider(LocalAppPalette provides palette) {
        MaterialTheme(
            colorScheme = palette.toColorScheme(),
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}
