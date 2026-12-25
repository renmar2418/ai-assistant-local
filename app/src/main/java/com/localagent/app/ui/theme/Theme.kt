package com.localagent.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class ThemePreference(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light")
}

@Immutable
data class ExtendedColors(
    val success: Color,
    val onSuccess: Color,
    val warning: Color,
    val danger: Color,
    val sparkleStart: Color,
    val sparkleEnd: Color,
    val codeBg: Color,
    val terminalBg: Color,
    val userBubbleBg: Color,
    val composerBg: Color,
    val hairline: Color
)

private val DarkExtended = ExtendedColors(
    success = Color(0xFF34D399),
    onSuccess = Color(0xFF042218),
    warning = Color(0xFFFBBF24),
    danger = Color(0xFFF87171),
    sparkleStart = Color(0xFF60A5FA),
    sparkleEnd = Color(0xFF38BDF8),
    codeBg = Color(0xFF0A0E14),
    terminalBg = Color(0xFF090C10),
    userBubbleBg = Color(0xFF1F2A3E),
    composerBg = Color(0xFF161C27),
    hairline = Color(0xFF2A3446)
)

private val LightExtended = ExtendedColors(
    success = Color(0xFF059669),
    onSuccess = Color(0xFFFFFFFF),
    warning = Color(0xFFD97706),
    danger = Color(0xFFDC2626),
    sparkleStart = Color(0xFF2563EB),
    sparkleEnd = Color(0xFF4F46E5),
    codeBg = Color(0xFFEFF3F8),
    terminalBg = Color(0xFF0F172A),
    userBubbleBg = Color(0xFFE6EEFF),
    composerBg = Color(0xFFFFFFFF),
    hairline = Color(0xFFD5DDE8)
)

val LocalExtendedColors = staticCompositionLocalOf { DarkExtended }

val LocalAgentColors: ExtendedColors
    @Composable
    get() = LocalExtendedColors.current

private val DarkColors = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF071936),
    primaryContainer = Color(0xFF1A2D4D),
    onPrimaryContainer = Color(0xFFBFDBFE),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF042218),
    secondaryContainer = Color(0xFF0E3427),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = Color(0xFF818CF8),
    onTertiary = Color(0xFF12143A),
    tertiaryContainer = Color(0xFF262A56),
    onTertiaryContainer = Color(0xFFE0E7FF),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF141923),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1B2230),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF263042),
    error = Color(0xFFF87171),
    onError = Color(0xFF2A0909)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF059669),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD1FAE5),
    onSecondaryContainer = Color(0xFF064E3B),
    tertiary = Color(0xFF4F46E5),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE0E7FF),
    onTertiaryContainer = Color(0xFF312E81),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFEEF2F7),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFD5DDE8),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF)
)

private val AppTypography = Typography(
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.SansSerif)
)

@Composable
fun LocalAgentTheme(
    preference: ThemePreference = ThemePreference.SYSTEM,
    content: @Composable () -> Unit
) {
    val isDark = when (preference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.DARK -> true
        ThemePreference.LIGHT -> false
    }
    val colors = if (isDark) DarkColors else LightColors
    val extended = if (isDark) DarkExtended else LightExtended

    CompositionLocalProvider(LocalExtendedColors provides extended) {
        MaterialTheme(
            colorScheme = colors,
            typography = AppTypography,
            content = content
        )
    }
}
