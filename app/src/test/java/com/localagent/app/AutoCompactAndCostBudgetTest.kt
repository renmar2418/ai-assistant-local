package com.localagent.app

import com.localagent.app.core.evals.HarnessDoctor
import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.llm.LlmClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LlmRequest
import com.localagent.app.core.llm.LlmResponse
import com.localagent.app.core.model.*
import com.localagent.app.core.storage.InMemoryCheckpointStore
import com.localagent.app.core.storage.InMemoryTraceStore
import com.localagent.app.core.tools.FileAccessManager
import com.localagent.app.core.tools.ToolRegistry
import com.localagent.app.core.tools.createFileTools
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class AutoCompactAndCostBudgetTest {

    @Test
    fun stickyAutoCompactionTriggersAtThresholdAndPersistsCheckpoint() = runBlocking {
        val ws = Files.createTempDirectory("autocompact_test").toFile()
        try {
            val fam = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply { registerAll(createFileTools(fam)) }
            val checkpoints = InMemoryCheckpointStore()
            val cfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://api.example.com/v1",
                modelName = "gemini-2.5-flash",
                contextLength = 1024
            )
            val client = object : LlmClient {
                override val providerType: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE
                override suspend fun generate(request: LlmRequest): LlmResponse =
                    LlmResponse(content = "Compacted session handled cleanly.", promptTokens = 300, completionTokens = 40)
            }

            val engine = AgentGraphEngine(
                llmClientProvider = { client },
                llmConfigProvider = { cfg },
                toolRegistry = registry,
                checkpointStore = checkpoints,
                traceStore = InMemoryTraceStore(),
                controlsNode = ControlsNode(registry, fam),
                workspaceDir = ws,
                fileAccessManager = fam
            )

            // Seed > 75% of 1024-token context across 10 prior messages
            val filler = "word ".repeat(90)
            val heavyHistory = (1..10).map { idx ->
                ChatMessage(
                    id = "hist-$idx",
                    role = if (idx % 2 == 1) ChatRole.USER else ChatRole.ASSISTANT,
                    content = "Turn $idx: $filler"
                )
            }

            val events = engine.startRun(
                threadId = "t-compact",
                userPrompt = "Continue task",
                policy = PermissionPolicy(
                    mode = PermissionMode.UNRESTRICTED,
                    autoCompactEnabled = true,
                    autoCompactThresholdRatio = 0.75f,
                    adaptiveEffortRoutingEnabled = false
                ),
                existingMessages = heavyHistory
            ).toList()

            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
            assertNotNull(completed)
            assertEquals(1, completed!!.state.autoCompactionsCount)
            assertTrue(events.filterIsInstance<GraphStreamEvent.HarnessTelemetryNotice>().any { it.category == "AUTO_COMPACT" })
            assertTrue("Expected persisted message count reduced", completed.state.messages.size < heavyHistory.size + 2)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun liveUsdCostCapTriggersGracefulWindDownAndFreeTierRemainsZeroCost() = runBlocking {
        val ws = Files.createTempDirectory("costcap_test").toFile()
        try {
            val fam = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply { registerAll(createFileTools(fam)) }

            val freeCfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                modelName = "google/gemma-3-27b-it:free"
            )
            assertEquals(0.0, HarnessDoctor.estimateTurnCostUsd(freeCfg, 100_000, 10_000), 1e-9)

            val paidCfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://api.anthropic.com/v1",
                modelName = "claude-opus-4-6"
            )
            var turn = 0
            val client = object : LlmClient {
                override val providerType: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    turn++
                    return if (turn == 1) {
                        // ~100k input @ $15/M = $1.50 -> immediately exceeds $0.50 cap after step 1!
                        LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc-1", "file_list", "{}")),
                            promptTokens = 100_000,
                            completionTokens = 1_000
                        )
                    } else {
                        // Graceful wind-down turn must attach zero tools
                        assertTrue("Wind-down synthesis must have empty tool list", request.tools.isEmpty())
                        LlmResponse(
                            content = "Wound down cleanly within USD guardrail.",
                            promptTokens = 1_000,
                            completionTokens = 100
                        )
                    }
                }
            }

            val engine = AgentGraphEngine(
                llmClientProvider = { client },
                llmConfigProvider = { paidCfg },
                toolRegistry = registry,
                checkpointStore = InMemoryCheckpointStore(),
                traceStore = InMemoryTraceStore(),
                controlsNode = ControlsNode(registry, fam),
                workspaceDir = ws,
                fileAccessManager = fam
            )

            val events = engine.startRun(
                threadId = "t-costcap",
                userPrompt = "List workspace repeatedly",
                policy = PermissionPolicy(
                    mode = PermissionMode.UNRESTRICTED,
                    maxRunCostUsd = 0.50,
                    gracefulBudgetWindDown = true,
                    adaptiveEffortRoutingEnabled = false
                )
            ).toList()

            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
            assertNotNull("Expected graceful wind-down completion", completed)
            assertTrue(completed!!.state.budgetWindDownTriggered)
            assertTrue(completed.state.runCostUsd >= 0.50)
            assertTrue(events.filterIsInstance<GraphStreamEvent.HarnessTelemetryNotice>().any { it.category == "COST_CAP" })
        } finally {
            ws.deleteRecursively()
        }
    }
}
