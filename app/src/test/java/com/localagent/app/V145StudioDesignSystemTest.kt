package com.localagent.app

import androidx.compose.ui.graphics.Color
import com.localagent.app.ui.components.CodeArtifactPreview
import com.localagent.app.ui.components.InChatOverlayTool
import com.localagent.app.ui.components.stripMarkdownForSpeech
import com.localagent.app.ui.screens.chat.overlayForToolName
import com.localagent.app.ui.theme.ThemePreference
import com.localagent.app.ui.theme.resolveStudioPalettePair
import org.junit.Assert.*
import org.junit.Test

/**
 * Unit verification suite for the v1.4.5 Editorial Minimalist Studio UI/UX Architecture:
 * - 4 Studio Theme palettes (System, Obsidian Dark, Warm Paper Light, OLED Pure Black)
 * - Read-Aloud TTS Markdown sanitizer (`stripMarkdownForSpeech`)
 * - Code/Diff Reader artifact model & tool overlay routing (including `code_exec` -> TERMINAL)
 */
class V145StudioDesignSystemTest {

    @Test
    fun studioPalettesResolveObsidianPaperAndPureBlackOledDistinctly() {
        val (oledScheme, oledExt) = resolveStudioPalettePair(ThemePreference.OLED, systemDark = false)
        assertEquals(Color(0xFF000000), oledScheme.background)
        assertTrue(oledExt.isOled)

        val (obsidianScheme, obsidianExt) = resolveStudioPalettePair(ThemePreference.DARK, systemDark = false)
        assertNotEquals(Color(0xFF000000), obsidianScheme.background)
        assertFalse(obsidianExt.isOled)

        val (paperScheme, paperExt) = resolveStudioPalettePair(ThemePreference.LIGHT, systemDark = true)
        assertEquals(Color(0xFFFAF9F6), paperScheme.background)
        assertFalse(paperExt.isOled)

        val (sysDarkScheme, _) = resolveStudioPalettePair(ThemePreference.SYSTEM, systemDark = true)
        val (sysLightScheme, _) = resolveStudioPalettePair(ThemePreference.SYSTEM, systemDark = false)
        assertEquals(obsidianScheme.background, sysDarkScheme.background)
        assertEquals(paperScheme.background, sysLightScheme.background)
    }

    @Test
    fun stripMarkdownForSpeechProducesCleanNaturalProse() {
        val md = """
            ## Summary
            Here is the [documentation](https://example.com) and **key result** with `code_exec`.
            ```kotlin
            fun hidden() = 42
            ```
            > Quote note
        """.trimIndent()
        val spoken = stripMarkdownForSpeech(md)
        assertFalse(spoken.contains("##"))
        assertFalse(spoken.contains("https://example.com"))
        assertFalse(spoken.contains("fun hidden"))
        assertTrue(spoken.contains("Summary"))
        assertTrue(spoken.contains("documentation"))
        assertTrue(spoken.contains("key result"))
        assertTrue(spoken.contains("code_exec"))
    }

    @Test
    fun overlayRoutingAndCodeArtifactPreviewWorkForAllStudioTools() {
        assertEquals(InChatOverlayTool.TERMINAL, overlayForToolName("code_exec"))
        assertEquals(InChatOverlayTool.TERMINAL, overlayForToolName("terminal_exec"))
        assertEquals(InChatOverlayTool.BROWSER, overlayForToolName("deep_research"))
        assertEquals(InChatOverlayTool.FILES, overlayForToolName("file_edit"))
        assertNull(overlayForToolName("memory_save"))

        val preview = CodeArtifactPreview(title = "Main.kt", language = "kotlin", content = "fun main() {}", isDiff = false)
        assertEquals("Main.kt", preview.title)
        assertFalse(preview.isDiff)
    }
}
