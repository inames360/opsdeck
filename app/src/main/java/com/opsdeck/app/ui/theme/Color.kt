package com.opsdeck.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Semantic colour roles for one theme. Status colours double as button containers, so each palette pairs them
 * with [onStatus] at >= 4.5:1 contrast (WCAG AA): pastel status + dark text in dark mode, deep status + light text in light mode.
 */
@Immutable
data class AppPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val surfaceVariant: Color,
    val outline: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val primary: Color,
    val accent: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val neutral: Color,
    val onStatus: Color,
    val terminalBackground: Color,
    val terminalSurface: Color,
    val terminalText: Color,
    val chartGrid: Color
)

val DarkAppPalette = AppPalette(
    isDark = true,
    background = Color(0xFF0B1220),
    surface = Color(0xFF121A2B),
    surfaceRaised = Color(0xFF172136),
    surfaceVariant = Color(0xFF1E2A40),
    outline = Color(0xFF2A3750),
    textPrimary = Color(0xFFE6EDF7),
    textSecondary = Color(0xFFA3B1C6),
    textMuted = Color(0xFF7F8EA5),
    primary = Color(0xFF38BDF8),
    accent = Color(0xFF8B93F8),
    success = Color(0xFF34D399),
    warning = Color(0xFFFBBF24),
    danger = Color(0xFFF87171),
    neutral = Color(0xFF7F8EA5),
    onStatus = Color(0xFF0B1220),
    terminalBackground = Color(0xFF050A12),
    terminalSurface = Color(0xFF0B1220),
    terminalText = Color(0xFFE2E8F0),
    chartGrid = Color(0xFF233049)
)

val LightAppPalette = AppPalette(
    isDark = false,
    background = Color(0xFFF3F5F9),
    surface = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE7ECF3),
    outline = Color(0xFFD3DBE6),
    textPrimary = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    textMuted = Color(0xFF5F6E82),
    primary = Color(0xFF0369A1),
    accent = Color(0xFF4F46E5),
    success = Color(0xFF047857),
    warning = Color(0xFFB45309),
    danger = Color(0xFFB91C1C),
    neutral = Color(0xFF5F6E82),
    onStatus = Color(0xFFFFFFFF),
    // Terminals stay dark in both themes (ANSI colours are designed for dark backgrounds)
    terminalBackground = Color(0xFF0B1220),
    terminalSurface = Color(0xFF121A2B),
    terminalText = Color(0xFFE2E8F0),
    chartGrid = Color(0xFFE2E8F0)
)
