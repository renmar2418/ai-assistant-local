package com.localagent.app.ui.designsystem

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Editorial Minimalist Studio Design Tokens (v1.4.5):
 * Warm charcoal & tactile paper surfaces, crisp hairlines, calm semantic accents,
 * generous spacing scale, and tactile spring/tween motion specs.
 */
object StudioSpacing {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object StudioRadii {
    val xs = 6.dp
    val sm = 10.dp
    val md = 14.dp
    val card = 16.dp
    val bubble = 18.dp
    val composer = 22.dp
    val sheet = 24.dp
    val pill = 999.dp
}

object StudioBorders {
    val hairline = 0.75.dp
    val subtle = 1.dp
    val focused = 1.25.dp
}

object StudioMotion {
    const val FAST_MS = 160
    const val STANDARD_MS = 240
    const val PULSE_MS = 1100

    fun <T> standardTween() = tween<T>(durationMillis = STANDARD_MS, easing = FastOutSlowInEasing)
    fun <T> crispSpring() = spring<T>(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow)
}

object StudioPalette {
    // Warm Obsidian Dark (Claude / Linear / Antigravity editorial charcoal)
    val ObsidianCanvas = Color(0xFF121211)
    val ObsidianSurface = Color(0xFF1A1A18)
    val ObsidianElevated = Color(0xFF232320)
    val ObsidianHairline = Color(0xFF2E2E2A)
    val ObsidianInk = Color(0xFFF3F2EE)
    val ObsidianMuted = Color(0xFF9C9A92)
    val ObsidianCodeBg = Color(0xFF0C0C0B)
    val ObsidianUserBubble = Color(0xFF252420)
    val ObsidianAccent = Color(0xFFD97757)
    val ObsidianAccentContainer = Color(0xFF33221B)
    val ObsidianAccentOnContainer = Color(0xFFF7C9B8)
    val ObsidianLink = Color(0xFF7AA7FF)

    // Warm Tactile Paper Light
    val PaperCanvas = Color(0xFFFAF9F6)
    val PaperSurface = Color(0xFFFFFFFF)
    val PaperElevated = Color(0xFFF2F0EA)
    val PaperHairline = Color(0xFFE5E2D9)
    val PaperInk = Color(0xFF191816)
    val PaperMuted = Color(0xFF6B6860)
    val PaperCodeBg = Color(0xFFF4F2EC)
    val PaperUserBubble = Color(0xFFEEECE5)
    val PaperAccent = Color(0xFFA63E1F) // WCAG AA >= 5.8:1 on #FFFFFF
    val PaperAccentContainer = Color(0xFFFBE7DF)
    val PaperAccentOnContainer = Color(0xFF5D210E)
    val PaperLink = Color(0xFF2563EB)

    // OLED Pure Black
    val OledCanvas = Color(0xFF000000)
    val OledSurface = Color(0xFF0B0B0A)
    val OledElevated = Color(0xFF151513)
    val OledHairline = Color(0xFF242421)
    val OledInk = Color(0xFFF5F5F2)
    val OledMuted = Color(0xFF9A9890)
    val OledCodeBg = Color(0xFF121210)
    val OledUserBubble = Color(0xFF181815)
    val OledAccent = Color(0xFFE07D5C)
    val OledAccentContainer = Color(0xFF2B1A14)
    val OledAccentOnContainer = Color(0xFFFAD1C2)

    // Semantic Status & Terminal Accents
    val DarkSuccess = Color(0xFF4ADE80)
    val LightSuccess = Color(0xFF15803D)
    val DarkWarning = Color(0xFFFBBF24)
    val LightWarning = Color(0xFFB45309)
    val DarkDanger = Color(0xFFF87171)
    val LightDanger = Color(0xFFDC2626)
    val TerminalText = Color(0xFFE5E5E0)
    val TerminalCommand = Color(0xFF7AA7FF)
    val TerminalSuccess = Color(0xFF4ADE80)
    val TerminalError = Color(0xFFF87171)
}
