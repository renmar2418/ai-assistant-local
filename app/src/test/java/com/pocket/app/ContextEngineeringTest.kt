package com.pocket.app

import com.pocket.app.core.llm.ContextEngineer
import com.pocket.app.core.llm.LlmConfig
import com.pocket.app.core.model.*
import com.pocket.app.core.rag.HybridRagEngine
import com.pocket.app.core.storage.InMemoryRagStore
import com.pocket.app.core.tools.ToolDefinition
import org.junit.Assert.*
import org.junit.Test

class ContextEngineeringTest {

    private val sampleTools = listOf(
        ToolDefinition("file_list", "list files", ToolCategory.FILES, ToolRiskLevel.READ_ONLY),
        ToolDefinition("terminal_exec", "run shell", ToolCategory.TERMINAL, ToolRiskLevel.EXECUTE_COMMAND),
        ToolDefinition("browser_open", "open url", ToolCategory.BROWSER, ToolRiskLevel.NETWORK_READ),
        ToolDefinition("github_repo_info", "repo info", ToolCategory.GITHUB, ToolRiskLevel.NETWORK_READ),
        ToolDefinition("mcp_local_notes_create", "save note", ToolCategory.MCP, ToolRiskLevel.WRITE_LOCAL)
    )

    @Test
    fun pureChatPromptOmitsToolSchemasWhenSmartContextEnabled() {
        val selected = ContextEngineer.selectToolsForPrompt(
            prompt = "hello",
            history = emptyList(),
            enabledTools = sampleTools,
            policy = PermissionPolicy(smartContextEnabled = true, executionStyle = ExecutionStyle.AUTO)
        )
        assertTrue("Pure chat should attach 0 tools to keep prefill lean", selected.isEmpty())
    }

    @Test
    fun actionPromptSelectsOnlyRelevantToolCategories() {
        val selected = ContextEngineer.selectToolsForPrompt(
            prompt = "please check github issues and list files in workspace",
            history = emptyList(),
            enabledTools = sampleTools,
            policy = PermissionPolicy(smartContextEnabled = true, executionStyle = ExecutionStyle.AUTO)
        )
        val names = selected.map { it.name }.toSet()
        assertTrue("github_repo_info" in names)
        assertTrue("file_list" in names)
        assertFalse("browser_open" in names)
        assertFalse("mcp_local_notes_create" in names)
    }

    @Test
    fun smartContextDisabledAttachesAllEnabledTools() {
        val selected = ContextEngineer.selectToolsForPrompt(
            prompt = "hello",
            history = emptyList(),
            enabledTools = sampleTools,
            policy = PermissionPolicy(smartContextEnabled = false, executionStyle = ExecutionStyle.AUTO)
        )
        assertEquals(sampleTools.size, selected.size)
    }

    @Test
    fun autoRagInjectsTopRelevantDocsAndExcludesOffTopic() {
        val rag = HybridRagEngine(InMemoryRagStore())
        rag.ingestText("Refund Policy", "Customers can request a full refund within 30 days of purchase.", "doc://refund")
        rag.ingestText("Botany", "Succulents store water in thick fleshy leaves and prefer bright sunlight.", "doc://plants")

        val pack = ContextEngineer.buildRagContextBlock(
            prompt = "What is the refund window for a purchase?",
            ragEngine = rag,
            policy = PermissionPolicy(smartContextEnabled = true)
        )
        assertTrue(pack.docCount >= 1)
        assertTrue(pack.block.contains("Refund Policy"))
        assertTrue(pack.block.contains("30 days"))
        assertFalse(pack.block.contains("Succulents"))
    }

    @Test
    fun defaultLlmConfigUsesCloudReadyContextBudget() {
        val cfg = LlmConfig()
        assertEquals(ModelProviderType.MOCK, cfg.providerType)
        assertEquals(32768, cfg.contextLength)
        assertEquals(2048, cfg.maxTokens)
    }
}
