package com.localagent.app.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.localagent.app.core.theme.CustomThemeManager
import com.localagent.app.core.theme.CustomThemePreset
import com.localagent.app.ui.designsystem.StudioAdaptiveLayout
import com.localagent.app.ui.designsystem.StudioPalette

enum class ThemePreference(val label: String) {
    SYSTEM("System"),
    DARK("Obsidian"),
    LIGHT("Paper"),
    OLED("OLED")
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
    val hairline: Color,
    val surfaceElevated: Color = Color(0xFF232320),
    val linkAccent: Color = Color(0xFF7AA7FF),
    val terminalText: Color = StudioPalette.TerminalText,
    val terminalCommand: Color = StudioPalette.TerminalCommand,
    val terminalSuccess: Color = StudioPalette.TerminalSuccess,
    val terminalError: Color = StudioPalette.TerminalError,
    val isOled: Boolean = false,
    val wallpaperStart: Color? = null,
    val wallpaperEnd: Color? = null
)

private val ObsidianExtended = ExtendedColors(
    success = StudioPalette.DarkSuccess,
    onSuccess = Color(0xFF042214),
    warning = StudioPalette.DarkWarning,
    danger = StudioPalette.DarkDanger,
    sparkleStart = StudioPalette.ObsidianAccent,
    sparkleEnd = Color(0xFFE89F7B),
    codeBg = StudioPalette.ObsidianCodeBg,
    terminalBg = Color(0xFF090908),
    userBubbleBg = StudioPalette.ObsidianUserBubble,
    composerBg = StudioPalette.ObsidianSurface,
    hairline = StudioPalette.ObsidianHairline,
    surfaceElevated = StudioPalette.ObsidianElevated,
    linkAccent = StudioPalette.ObsidianLink,
    isOled = false
)

private val OledExtended = ExtendedColors(
    success = StudioPalette.DarkSuccess,
    onSuccess = Color(0xFF042214),
    warning = StudioPalette.DarkWarning,
    danger = StudioPalette.DarkDanger,
    sparkleStart = StudioPalette.OledAccent,
    sparkleEnd = Color(0xFFF0A686),
    codeBg = StudioPalette.OledCodeBg,
    terminalBg = Color(0xFF050504),
    userBubbleBg = StudioPalette.OledUserBubble,
    composerBg = StudioPalette.OledSurface,
    hairline = StudioPalette.OledHairline,
    surfaceElevated = StudioPalette.OledElevated,
    linkAccent = StudioPalette.ObsidianLink,
    isOled = true
)

private val PaperExtended = ExtendedColors(
    success = StudioPalette.LightSuccess,
    onSuccess = Color(0xFFFFFFFF),
    warning = StudioPalette.LightWarning,
    danger = StudioPalette.LightDanger,
    sparkleStart = StudioPalette.PaperAccent,
    sparkleEnd = Color(0xFFDC7E5D),
    codeBg = StudioPalette.PaperCodeBg,
    terminalBg = Color(0xFF141413),
    userBubbleBg = StudioPalette.PaperUserBubble,
    composerBg = StudioPalette.PaperSurface,
    hairline = StudioPalette.PaperHairline,
    surfaceElevated = StudioPalette.PaperElevated,
    linkAccent = StudioPalette.PaperLink,
    isOled = false
)

val LocalExtendedColors = staticCompositionLocalOf { ObsidianExtended }
val LocalStudioAdaptiveLayout = staticCompositionLocalOf { StudioAdaptiveLayout() }

val LocalAgentColors: ExtendedColors
    @Composable
    get() = LocalExtendedColors.current

val LocalAdaptiveLayout: StudioAdaptiveLayout
    @Composable
    get() = LocalStudioAdaptiveLayout.current

private val ObsidianColors = darkColorScheme(
    primary = StudioPalette.ObsidianAccent,
    onPrimary = Color(0xFF1F0C06),
    primaryContainer = StudioPalette.ObsidianAccentContainer,
    onPrimaryContainer = StudioPalette.ObsidianAccentOnContainer,
    secondary = StudioPalette.DarkSuccess,
    onSecondary = Color(0xFF042214),
    secondaryContainer = Color(0xFF11291B),
    onSecondaryContainer = Color(0xFFB6F5CB),
    tertiary = StudioPalette.ObsidianLink,
    onTertiary = Color(0xFF0B1C3D),
    tertiaryContainer = Color(0xFF1B273D),
    onTertiaryContainer = Color(0xFFD6E4FF),
    background = StudioPalette.ObsidianCanvas,
    onBackground = StudioPalette.ObsidianInk,
    surface = StudioPalette.ObsidianSurface,
    onSurface = StudioPalette.ObsidianInk,
    surfaceVariant = StudioPalette.ObsidianElevated,
    onSurfaceVariant = StudioPalette.ObsidianMuted,
    outline = Color(0xFF3F3F39),
    outlineVariant = StudioPalette.ObsidianHairline,
    error = StudioPalette.DarkDanger,
    onError = Color(0xFF2B0A0A)
)

private val OledColors = darkColorScheme(
    primary = StudioPalette.OledAccent,
    onPrimary = Color(0xFF1F0C06),
    primaryContainer = StudioPalette.OledAccentContainer,
    onPrimaryContainer = StudioPalette.OledAccentOnContainer,
    secondary = StudioPalette.DarkSuccess,
    onSecondary = Color(0xFF042214),
    secondaryContainer = Color(0xFF0C2215),
    onSecondaryContainer = Color(0xFFB6F5CB),
    tertiary = StudioPalette.ObsidianLink,
    onTertiary = Color(0xFF0B1C3D),
    tertiaryContainer = Color(0xFF141E30),
    onTertiaryContainer = Color(0xFFD6E4FF),
    background = StudioPalette.OledCanvas,
    onBackground = StudioPalette.OledInk,
    surface = StudioPalette.OledSurface,
    onSurface = StudioPalette.OledInk,
    surfaceVariant = StudioPalette.OledElevated,
    onSurfaceVariant = StudioPalette.OledMuted,
    outline = Color(0xFF33332E),
    outlineVariant = StudioPalette.OledHairline,
    error = StudioPalette.DarkDanger,
    onError = Color(0xFF2B0A0A)
)

private val PaperColors = lightColorScheme(
    primary = StudioPalette.PaperAccent,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = StudioPalette.PaperAccentContainer,
    onPrimaryContainer = StudioPalette.PaperAccentOnContainer,
    secondary = StudioPalette.LightSuccess,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCFCE7),
    onSecondaryContainer = Color(0xFF14532D),
    tertiary = StudioPalette.PaperLink,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDBEAFE),
    onTertiaryContainer = Color(0xFF1E3A8A),
    background = StudioPalette.PaperCanvas,
    onBackground = StudioPalette.PaperInk,
    surface = StudioPalette.PaperSurface,
    onSurface = StudioPalette.PaperInk,
    surfaceVariant = StudioPalette.PaperElevated,
    onSurfaceVariant = StudioPalette.PaperMuted,
    outline = Color(0xFFC8C4B8),
    outlineVariant = StudioPalette.PaperHairline,
    error = StudioPalette.LightDanger,
    onError = Color(0xFFFFFFFF)
)

private val StudioTypography = Typography(
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
    titleMedium = TextStyle(fontSize = 15.5.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    labelSmall = TextStyle(fontSize = 10.5.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp, fontFamily = FontFamily.SansSerif)
)

fun resolveStudioPalettePair(
    preference: ThemePreference,
    systemDark: Boolean,
    themePreset: CustomThemePreset? = null
): Pair<androidx.compose.material3.ColorScheme, ExtendedColors> {
    val (baseColors, baseExt) = when (preference) {
        ThemePreference.OLED -> OledColors to OledExtended
        ThemePreference.DARK -> ObsidianColors to ObsidianExtended
        ThemePreference.LIGHT -> PaperColors to PaperExtended
        ThemePreference.SYSTEM -> if (systemDark) ObsidianColors to ObsidianExtended else PaperColors to PaperExtended
    }
    if (themePreset == null || themePreset.id == "studio_default") {
        return baseColors to baseExt
    }
    val isDark = when (preference) {
        ThemePreference.LIGHT -> false
        ThemePreference.DARK, ThemePreference.OLED -> true
        ThemePreference.SYSTEM -> systemDark
    }
    val primaryOverride = CustomThemeManager.parseColorArgb(
        if (isDark) themePreset.darkPrimaryHex else themePreset.lightPrimaryHex
    )?.let { Color(it) }
    val codeBgOverride = CustomThemeManager.parseColorArgb(
        if (isDark) themePreset.darkCodeBgHex else themePreset.lightCodeBgHex
    )?.let { Color(it) }
    val linkOverride = CustomThemeManager.parseColorArgb(
        if (isDark) themePreset.darkLinkHex else themePreset.lightLinkHex
    )?.let { Color(it) }
    val wpStart = if (isDark) CustomThemeManager.parseColorArgb(themePreset.wallpaperGradientStartHex)?.let { Color(it) } else null
    val wpEnd = if (isDark) CustomThemeManager.parseColorArgb(themePreset.wallpaperGradientEndHex)?.let { Color(it) } else null

    val tunedColors = if (primaryOverride != null) {
        baseColors.copy(
            primary = primaryOverride,
            primaryContainer = primaryOverride.copy(alpha = if (isDark) 0.22f else 0.14f),
            tertiary = linkOverride ?: baseColors.tertiary
        )
    } else baseColors
    val tunedExt = baseExt.copy(
        sparkleStart = primaryOverride ?: baseExt.sparkleStart,
        codeBg = if (preference == ThemePreference.OLED) baseExt.codeBg else (codeBgOverride ?: baseExt.codeBg),
        linkAccent = linkOverride ?: baseExt.linkAccent,
        wallpaperStart = if (preference == ThemePreference.OLED) null else wpStart,
        wallpaperEnd = if (preference == ThemePreference.OLED) null else wpEnd
    )
    return tunedColors to tunedExt
}

@Composable
fun LocalAgentTheme(
    preference: ThemePreference = ThemePreference.SYSTEM,
    themePreset: CustomThemePreset? = null,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val isDark = when (preference) {
        ThemePreference.SYSTEM -> systemDark
        ThemePreference.DARK, ThemePreference.OLED -> true
        ThemePreference.LIGHT -> false
    }
    val (colors, extended) = resolveStudioPalettePair(preference, systemDark, themePreset)

    // Dynamic Status & Navigation Bar icon contrast sync (v1.4.5 Tactile Polish Pack)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity()
            if (activity != null) {
                val controller = WindowCompat.getInsetsController(activity.window, view)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    val config = LocalConfiguration.current
    val baseDensity = LocalDensity.current
    val adaptiveLayout = remember(config.screenWidthDp) {
        StudioAdaptiveLayout.fromScreenWidthDp(config.screenWidthDp)
    }
    // Responsive DPI & Accessibility clamp: keeps text legible across display/font scaling without clipping single-line pills
    val clampedDensity = remember(baseDensity.density, baseDensity.fontScale, adaptiveLayout.isNarrow) {
        val maxScale = if (adaptiveLayout.isNarrow) 1.08f else 1.16f
        Density(
            density = baseDensity.density,
            fontScale = baseDensity.fontScale.coerceIn(0.85f, maxScale)
        )
    }

    CompositionLocalProvider(
        LocalExtendedColors provides extended,
        LocalStudioAdaptiveLayout provides adaptiveLayout,
        LocalDensity provides clampedDensity
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = StudioTypography,
            content = content
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
