package com.localagent.app

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.llm.ContextEngineer
import com.localagent.app.core.llm.ToolOutputDistiller
import com.localagent.app.core.model.*
import com.localagent.app.core.storage.InMemoryCheckpointStore
import com.localagent.app.core.storage.InMemoryTraceStore
import com.localagent.app.core.tools.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ToolOutputDistillerAndSearchTest {

    @Test
    fun distillerExtractsMiddleCompilerErrorAndSpillsRawLog() {
        val scratchDir = Files.createTempDirectory("distiller_scratch").toFile()
        try {
            val rawLog = buildString {
                repeat(40) { i -> appendLine("Compiling module step $i ... OK [padding text to exceed budget cleanly]") }
                appendLine("e: file:///src/Parser.kt:42:19 Unresolved reference: missingSymbol")
                appendLine("AssertionError: Expected 42 but got 41")
                repeat(40) { i -> appendLine("Cleaning temporary artifact $i ... done [more padding text here]") }
                appendLine("BUILD FAILED in 4s — 12 tests passed, 1 failed")
            }

            val distilled = ToolOutputDistiller.distillWithSpill(
                toolName = "terminal_exec",
                output = rawLog,
                toolCallId = "tc-build-1",
                maxChars = 1_200,
                scratchDir = scratchDir
            )

            assertTrue("Expected Log-Distilled header", distilled.contains("Log-Distilled terminal_exec"))
            assertTrue("Expected middle compiler error preserved", distilled.contains("Unresolved reference: missingSymbol"))
            assertTrue("Expected assertion failure preserved", distilled.contains("AssertionError: Expected 42 but got 41"))
            assertTrue("Expected build summary preserved", distilled.contains("BUILD FAILED"))
            assertTrue("Expected raw spill file written", File(scratchDir, "tool_tc-build-1.txt").exists())
        } finally {
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun toolSearchDiscoversDeferredToolsAndProgressiveSelectionAttachesThem() = runBlocking {
        val ws = Files.createTempDirectory("tool_search_test").toFile()
        try {
            val fam = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply {
                registerAll(createFileTools(fam))
                register(object : AgentTool {
                    override val definition = ToolDefinition(
                        name = "github_list_prs",
                        description = "List open pull requests in a GitHub repository",
                        category = ToolCategory.GITHUB,
                        riskLevel = ToolRiskLevel.NETWORK_READ
                    )
                    override suspend fun execute(argumentsJson: String, context: ToolExecutionContext) =
                        ToolResult(true, "[]")
                })
                register(object : AgentTool {
                    override val definition = ToolDefinition(
                        name = "mcp_local_notes_create",
                        description = "Create a persistent local note in MCP storage",
                        category = ToolCategory.MCP,
                        riskLevel = ToolRiskLevel.WRITE_LOCAL
                    )
                    override suspend fun execute(argumentsJson: String, context: ToolExecutionContext) =
                        ToolResult(true, "saved")
                })
            }

            val engine = AgentGraphEngine(
                llmClientProvider = { com.localagent.app.core.llm.MockLlmClient() },
                llmConfigProvider = { com.localagent.app.core.llm.LlmConfig(ModelProviderType.MOCK) },
                toolRegistry = registry,
                checkpointStore = InMemoryCheckpointStore(),
                traceStore = InMemoryTraceStore(),
                controlsNode = ControlsNode(registry, fam),
                workspaceDir = ws,
                fileAccessManager = fam
            )
            registry.registerAll(
                createHarnessMetaTools(
                    workspaceDir = ws,
                    toolRegistryProvider = { registry },
                    graphEngineProvider = { engine }
                )
            )

            val policy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED, progressiveCloudTools = true)
            val allDefs = registry.listDefinitions(policy)

            // Before tool_search: progressive cloud mode pins core tools and omits deferred GitHub/MCP tools
            val initialSelected = ContextEngineer.selectToolsForPrompt(
                prompt = "Check pull requests",
                history = emptyList(),
                enabledTools = allDefs,
                policy = policy,
                isCompactTier = false,
                unlockedDeferredTools = emptySet()
            )
            assertTrue(initialSelected.any { it.name == "tool_search" })
            assertFalse(initialSelected.any { it.name == "github_list_prs" })
            val summary = ContextEngineer.buildDeferredToolSummary(allDefs, initialSelected)
            assertTrue(summary.contains("GitHub"))

            // Invoke tool_search for pull requests
            val searchTool = registry.get("tool_search")!!
            val res = searchTool.execute("""{"query":"github pull request","limit":4}""", ToolExecutionContext("t1", policy))
            assertTrue(res.success)
            assertTrue("github_list_prs" in res.unlockedTools)

            // After tool_search: unlocked deferred tool is now attached!
            val nextSelected = ContextEngineer.selectToolsForPrompt(
                prompt = "Check pull requests",
                history = emptyList(),
                enabledTools = allDefs,
                policy = policy,
                isCompactTier = false,
                unlockedDeferredTools = res.unlockedTools
            )
            assertTrue(nextSelected.any { it.name == "github_list_prs" })
        } finally {
            ws.deleteRecursively()
        }
    }
}
