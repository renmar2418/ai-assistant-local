package com.localagent.app

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.graph.CriticReviewGate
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
import java.io.File
import java.nio.file.Files

class CriticReviewGateTest {

    private val cloudActorCfg = LlmConfig(
        providerType = ModelProviderType.OPENAI_COMPATIBLE,
        baseUrl = "https://api.example.com/v1",
        modelName = "gemini-2.5-flash",
        apiKey = "test-key"
    )

    private val cloudCriticCfg = LlmConfig(
        providerType = ModelProviderType.OPENAI_COMPATIBLE,
        baseUrl = "https://api.example.com/v1",
        modelName = "claude-sonnet-4-6",
        apiKey = "test-key"
    )

    @Test
    fun criticSkipsWhenDisabledOrNoFilesModifiedOrLocalGgufNotOptedIn() {
        val baseState = AgentGraphState(
            threadId = "t-skip",
            traceId = "tr-skip",
            userPrompt = "Edit file",
            messages = listOf(ChatMessage("u1", ChatRole.USER, "Edit file")),
            fileSnapshots = listOf(FileRollbackSnapshot("s1", "app.txt", true, "old", turnUserMessageId = "u1"))
        )

        assertFalse(CriticReviewGate.shouldRun(baseState.copy(policy = PermissionPolicy(criticGateEnabled = false)), cloudActorCfg, cloudCriticCfg))
        assertFalse(CriticReviewGate.shouldRun(baseState.copy(fileSnapshots = emptyList(), policy = PermissionPolicy(criticGateEnabled = true)), cloudActorCfg, cloudCriticCfg))

        val ggufCfg = LlmConfig(providerType = ModelProviderType.LOCAL_GGUF, modelName = "local.gguf")
        assertFalse(CriticReviewGate.shouldRun(baseState.copy(policy = PermissionPolicy(criticGateEnabled = true, criticAllowLocalGguf = false)), ggufCfg, ggufCfg))
        assertTrue(CriticReviewGate.shouldRun(baseState.copy(policy = PermissionPolicy(criticGateEnabled = true, criticAllowLocalGguf = true)), ggufCfg, ggufCfg))
    }

    @Test
    fun criticBouncesOnDefectThenCompletesAndAccumulatesCostPreservingActorPrefix() = runBlocking {
        val ws = Files.createTempDirectory("critic_gate_test").toFile()
        try {
            File(ws, "calc.txt").writeText("result=0\n")
            val fam = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply { registerAll(createFileTools(fam)) }

            var actorStep = 0
            val capturedCriticRequests = mutableListOf<LlmRequest>()
            val actorClient = object : LlmClient {
                override val providerType: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    actorStep++
                    return when (actorStep) {
                        1 -> LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc-1", "file_write", """{"path":"calc.txt","content":"result=41\n"}""")),
                            promptTokens = 1000,
                            completionTokens = 100
                        )
                        2 -> LlmResponse(
                            content = "Updated calc.txt to 41.",
                            promptTokens = 1200,
                            completionTokens = 80
                        )
                        3 -> {
                            // After Critic bounce, verify Critic feedback was injected cleanly
                            assertTrue(request.messages.any { it.content.contains("Read-Only Critic Review") })
                            LlmResponse(
                                content = "",
                                toolCalls = listOf(ToolCallRequest("tc-2", "file_write", """{"path":"calc.txt","content":"result=42\n"}""")),
                                promptTokens = 1400,
                                completionTokens = 90
                            )
                        }
                        else -> LlmResponse(
                            content = "Fixed calc.txt to 42 as requested.",
                            promptTokens = 1500,
                            completionTokens = 60
                        )
                    }
                }
            }

            val criticClient = object : LlmClient {
                override val providerType: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    capturedCriticRequests.add(request)
                    // Prefix-safe check: Critic call must be isolated read-only (0 tools, 2 messages)
                    assertTrue(request.tools.isEmpty())
                    assertEquals(2, request.messages.size)
                    return LlmResponse(
                        content = """{"approved":false,"severity":"MAJOR","issues":["calc.txt wrote 41 instead of 42"],"suggestedFix":"Update calc.txt to result=42"}""",
                        promptTokens = 600,
                        completionTokens = 120
                    )
                }
            }

            val engine = AgentGraphEngine(
                llmClientProvider = { actorClient },
                llmConfigProvider = { cloudActorCfg },
                toolRegistry = registry,
                checkpointStore = InMemoryCheckpointStore(),
                traceStore = InMemoryTraceStore(),
                controlsNode = ControlsNode(registry, fam),
                workspaceDir = ws,
                fileAccessManager = fam,
                llmClientForConfigProvider = { cfg ->
                    if (cfg.modelName == cloudCriticCfg.modelName) criticClient else actorClient
                },
                criticConfigProvider = { cloudCriticCfg }
            )

            val policy = PermissionPolicy(
                mode = PermissionMode.UNRESTRICTED,
                criticGateEnabled = true,
                maxCriticRounds = 1,
                adaptiveEffortRoutingEnabled = false
            )
            val events = engine.startRun("t-critic-1", "Set calc.txt to result=42", policy).toList()
            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()

            assertNotNull("Expected run to complete after Critic refinement", completed)
            assertEquals(1, capturedCriticRequests.size)
            assertEquals(1, completed!!.state.criticReviewRounds)
            assertEquals("result=42\n", File(ws, "calc.txt").readText())
            assertTrue("Expected Critic bounce notice", events.filterIsInstance<GraphStreamEvent.HarnessTelemetryNotice>().any { it.category == "CRITIC_BOUNCE" })
            assertTrue("Expected Critic + Actor cost accumulated", completed.state.runCostUsd > 0.0)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun criticFailsOpenOnMalformedJsonOrTransportError() = runBlocking {
        val ws = Files.createTempDirectory("critic_failopen_test").toFile()
        try {
            val fam = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply { registerAll(createFileTools(fam)) }
            var calls = 0
            val actorClient = object : LlmClient {
                override val providerType: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    calls++
                    return if (calls == 1) {
                        LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc-1", "file_write", """{"path":"note.txt","content":"ok"}"""))
                        )
                    } else {
                        LlmResponse(content = "Done writing note.txt.")
                    }
                }
            }
            val brokenCritic = object : LlmClient {
                override val providerType: ModelProviderType = ModelProviderType.OPENAI_COMPATIBLE
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    throw IllegalStateException("Critic API 503")
                }
            }

            val engine = AgentGraphEngine(
                llmClientProvider = { actorClient },
                llmConfigProvider = { cloudActorCfg },
                toolRegistry = registry,
                checkpointStore = InMemoryCheckpointStore(),
                traceStore = InMemoryTraceStore(),
                controlsNode = ControlsNode(registry, fam),
                workspaceDir = ws,
                fileAccessManager = fam,
                llmClientForConfigProvider = { cfg ->
                    if (cfg.modelName == cloudCriticCfg.modelName) brokenCritic else actorClient
                },
                criticConfigProvider = { cloudCriticCfg }
            )

            val events = engine.startRun(
                "t-critic-failopen",
                "Write note.txt",
                PermissionPolicy(mode = PermissionMode.UNRESTRICTED, criticGateEnabled = true, adaptiveEffortRoutingEnabled = false)
            ).toList()

            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
            assertNotNull("Critic error must fail open and let Actor complete", completed)
            assertEquals("Done writing note.txt.", completed!!.state.finalAnswer)
        } finally {
            ws.deleteRecursively()
        }
    }
}
