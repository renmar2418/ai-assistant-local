package com.localagent.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.localagent.app.core.graph.SnapshotRewindManager
import com.localagent.app.core.graph.ToolExecutionBatcher
import com.localagent.app.core.llm.HarnessPromptBuilder
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.model.*
import com.localagent.app.core.skills.CustomAgentRegistry
import com.localagent.app.core.skills.PersonaEngine
import com.localagent.app.core.skills.SkillEngine
import com.localagent.app.core.tools.ToolRegistry
import com.localagent.app.ui.BookmarkedMessage
import com.localagent.app.ui.ComposerDraftState
import com.localagent.app.ui.StreamingUiState
import com.localagent.app.ui.designsystem.StudioPalette
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class V147StudioPolishTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = fg.luminance().toDouble()
        val l2 = bg.luminance().toDouble()
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    @Test
    fun paperAccentMeetsWcagAaContrastOnWhiteAndOledCodeSeparatesFromSurface() {
        val ratio = contrastRatio(StudioPalette.PaperAccent, Color.White)
        assertTrue("Expected PaperAccent WCAG AA >= 4.5:1 on white, got $ratio", ratio >= 4.5)
        assertNotEquals(StudioPalette.OledCodeBg, StudioPalette.OledSurface)
    }

    @Test
    fun personaEngineSeedsStarterPersonasCachesAndLoadsCustomPersona() {
        val ws = tmp.newFolder("ws_personas")
        val engine = PersonaEngine(ws)
        val seeded = engine.listPersonas()
        assertTrue(seeded.any { it.id == PersonaEngine.DEFAULT_PERSONA_ID })
        assertTrue(seeded.any { it.id == "coding-partner" })
        assertTrue(seeded.any { it.id == "concise-assistant" })
        assertTrue(seeded.any { it.id == "deep-researcher" })

        val customFile = File(engine.personasDir, "android-architect.md")
        customFile.writeText(
            """
            ---
            id: android-architect
            name: Android Architect
            tagline: Compose & NDK specialist
            ---
            Focus on Jetpack Compose, Kotlin coroutines, and Android NDK safety.
            """.trimIndent()
        )
        engine.invalidateCache()
        val found = engine.findById("android-architect")
        assertEquals("Android Architect", found.name)
        assertTrue(found.instructions.contains("Jetpack Compose"))
    }

    @Test
    fun skillEngineAndCustomAgentRegistryCacheAndRefreshOnNewFile() {
        val ws = tmp.newFolder("ws_cache")
        val skills = SkillEngine(ws)
        val initialSkillCount = skills.listSkills().size
        assertEquals(initialSkillCount, skills.listSkills().size)

        File(skills.skillsDir, "audit-check.md").writeText("---\ncommand: audit-check\ntitle: Audit\ndescription: Test\n---\nRun checks.")
        skills.invalidateCache()
        assertTrue(skills.listSkills().any { it.command == "audit-check" })

        val agents = CustomAgentRegistry(ws)
        val initialAgentCount = agents.listAgents().size
        assertEquals(initialAgentCount, agents.listAgents().size)

        File(agents.harnessAgentsDir, "perf-scout.md").writeText("---\nname: perf-scout\ndescription: Perf\n---\nCheck perf.")
        agents.invalidateCache()
        assertNotNull(agents.findByName("perf-scout"))
    }

    @Test
    fun harnessPromptBuilderIncludesActivePersonaAndComputesTokenBreakdown() {
        val ws = tmp.newFolder("ws_prompt")
        val state = AgentGraphState(threadId = "t1", traceId = "tr-1", userPrompt = "Optimize Compose recomposition")
        val cfg = LlmConfig(providerType = ModelProviderType.OPENAI_COMPATIBLE, modelName = "test-model", contextLength = 32768)
        val prompt = HarnessPromptBuilder.buildSystemPrompt(
            state = state,
            config = cfg,
            workspaceDir = ws,
            personaPrompt = "Active Persona: Coding Partner — surgical diffs."
        )
        assertTrue(prompt.contains("Active Persona: Coding Partner"))

        val msgs = listOf(
            ChatMessage("u1", ChatRole.USER, "Explain Compose stability and recomposition"),
            ChatMessage("t1", ChatRole.TOOL, "File contents ".repeat(50), toolName = "file_read"),
            ChatMessage("a1", ChatRole.ASSISTANT, "Use @Immutable models and isolate hot StateFlows.")
        )
        val bd = HarnessPromptBuilder.estimateTokenBreakdown(
            messages = msgs,
            enabledToolCount = 10,
            ragChunkCount = 2,
            config = cfg,
            personaPrompt = "Coding Partner"
        )
        assertTrue(bd.systemTokens > 0)
        assertTrue(bd.ragTokens > 0)
        assertTrue(bd.toolsTokens > 0)
        assertTrue(bd.historyTokens > 0)
        assertEquals(bd.systemTokens + bd.ragTokens + bd.toolsTokens + bd.historyTokens, bd.totalTokens)
    }

    @Test
    fun extractedSnapshotManagerAndStreamingDraftStatesWorkCleanly() {
        val ws = tmp.newFolder("ws_snap")
        val target = File(ws, "demo.txt").apply { writeText("v1") }
        val mgr = SnapshotRewindManager(workspaceDir = ws)
        val snap = FileRollbackSnapshot(id = "s1", path = "demo.txt", existedBefore = true, previousContent = "v0")
        val diff = mgr.getDiffPreview(snap, allFilesAccessEnabled = false)
        assertTrue(diff.contains("-v1") || diff.contains("+v0"))
        val restored = mgr.restoreSnapshot(snap, allFilesAccessEnabled = false)
        assertTrue(restored.isSuccess)
        assertEquals("v0", target.readText())

        val batcher = ToolExecutionBatcher(ToolRegistry())
        assertNotNull(batcher)

        val stream = StreamingUiState(isRunning = true, streamingText = "hello", activeNodeLabel = "AGENT")
        val draft = ComposerDraftState(text = "unsent draft", skills = listOf("plan"))
        assertEquals("unsent draft", draft.text)
        assertTrue(stream.isRunning)

        val bm = BookmarkedMessage("thread-1", "msg-1", "ASSISTANT", "Saved insight", timestampMs = 1_700_000_000_000L)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val decoded = json.decodeFromString<BookmarkedMessage>(json.encodeToString(bm))
        assertEquals(bm, decoded)
    }
}
