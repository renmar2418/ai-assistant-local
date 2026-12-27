package com.localagent.app

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.llm.*
import com.localagent.app.core.mcp.HttpMcpClient
import com.localagent.app.core.mcp.LocalMcpServer
import com.localagent.app.core.mcp.McpClientManager
import com.localagent.app.core.model.*
import com.localagent.app.core.multiagent.MultiAgentCoordinator
import com.localagent.app.core.storage.InMemoryCheckpointStore
import com.localagent.app.core.storage.InMemoryMcpServerConfigStore
import com.localagent.app.core.storage.InMemoryNotesTasksStore
import com.localagent.app.core.storage.InMemoryTraceStore
import com.localagent.app.core.tools.*
import com.localagent.app.ui.components.TurnTimelineGrouper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive verification suite for the v1.4.4 Agent Reliability Mega-Patch (all 7 bugs):
 * 1) Turn-2+ tool-call history preservation & orphan tool sanitizer + TurnTimelineGrouper
 * 2) OkHttp SSE cancellation on Stop + STOPPED checkpoint status with preserved partial text
 * 3) Native Anthropic Messages API (`sk-ant-`) + `stream_options` + same-model XML `<tool_call>` fallback + Failover rotation
 * 4) Multi-Agent Team parent checkpoint persistence, hybrid LLM decomposition & parent-coordinated HITL resume
 * 5) HITL resume preserving the turn's original `llmConfigOverride`
 * 6) BrowserController page-load await & JSON-encoded JS string escaping
 * 7) Authenticated External MCP servers (Bearer + SSE JSON-RPC) & per-server health reporting
 */
class V144AgentReliabilityPatchTest {

    @Test
    fun bug1_turn2PreservesAssistantToolCallsAndSanitizesOrphanedToolHistory() = runTest {
        val ws = Files.createTempDirectory("la_v144_hist_").toFile()
        try {
            File(ws, "notes.txt").writeText("hello v1.4.4")
            val fm = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply { registerAll(createFileTools(fm)) }
            val cpStore = InMemoryCheckpointStore()
            val turn2Requests = mutableListOf<List<ChatMessage>>()

            val callNum = AtomicInteger(0)
            val mock = MockLlmClient { req ->
                val n = callNum.incrementAndGet()
                if (n >= 3) turn2Requests.add(req.messages)
                when (n) {
                    // Turn 1: pure tool call (empty prose + empty thinking!)
                    1 -> LlmResponse("", listOf(ToolCallRequest("tc-1", "file_read", """{"path":"notes.txt"}""", "k-1")))
                    2 -> LlmResponse("Read notes.txt cleanly.")
                    // Turn 2: follow-up turn
                    else -> LlmResponse("Turn 2 answered cleanly.")
                }
            }

            val engine = AgentGraphEngine({ mock }, { LlmConfig(ModelProviderType.MOCK) }, registry, cpStore, InMemoryTraceStore(), workspaceDir = ws)
            val t1 = engine.startRun("t-hist", "read notes.txt", PermissionPolicy(mode = PermissionMode.UNRESTRICTED)).toList()
            assertTrue(t1.any { it is GraphStreamEvent.RunCompleted })

            // Simulate a UI list that dropped the pure-tool ASSISTANT message; checkpoint must still win!
            val brokenUiList = listOf(
                ChatMessage("u1", ChatRole.USER, "read notes.txt"),
                ChatMessage("tool1", ChatRole.TOOL, "hello v1.4.4", toolCallId = "tc-1", toolName = "file_read"),
                ChatMessage("a2", ChatRole.ASSISTANT, "Read notes.txt cleanly.")
            )
            val t2 = engine.startRun("t-hist", "what did it say?", PermissionPolicy(mode = PermissionMode.UNRESTRICTED), existingMessages = brokenUiList).toList()
            assertTrue(t2.any { it is GraphStreamEvent.RunCompleted })

            val reqMsgs = turn2Requests.single()
            val toolIdx = reqMsgs.indexOfFirst { it.role == ChatRole.TOOL }
            assertTrue("Turn 2 must keep tool observation", toolIdx > 0)
            assertEquals("Preceding message must be ASSISTANT with toolCalls", ChatRole.ASSISTANT, reqMsgs[toolIdx - 1].role)
            assertTrue(reqMsgs[toolIdx - 1].toolCalls.any { it.id == "tc-1" })

            // Direct sanitizer test on legacy corrupted history without checkpoint
            val healed = AgentGraphEngine.sanitizeToolMessageHistory(brokenUiList)
            assertTrue("Orphaned TOOL row must be converted away from ChatRole.TOOL", healed.none { it.role == ChatRole.TOOL })
            assertTrue(healed.any { it.role == ChatRole.SYSTEM && it.content.contains("hello v1.4.4") })

            // TurnTimelineGrouper must never emit an empty ActivityGroup for a lone pure-tool ASSISTANT placeholder
            val grouped = TurnTimelineGrouper.group(
                listOf(
                    ChatMessage("u1", ChatRole.USER, "hi"),
                    ChatMessage("a1", ChatRole.ASSISTANT, "", toolCalls = listOf(ToolCallRequest("tc-1", "file_list", "{}")))
                )
            )
            assertEquals("Only UserBubble should be emitted before tool output arrives", 1, grouped.size)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun bug2_sseCancelsPromptlyOnStopAndCheckpointSavesStoppedPartialOutput() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // Enqueue a hanging SSE response (body delayed 10s) to verify OkHttp call.cancel() aborts fast
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"Hello \"}}]}\n\n")
                    .setBodyDelay(5, TimeUnit.SECONDS)
            )

            val client = OpenAiCompatibleClient()
            val cfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "test-key",
                modelName = "test-model"
            )
            val t0 = System.currentTimeMillis()
            val job = launch {
                runCatching {
                    client.streamGenerate(LlmRequest(listOf(ChatMessage("u", ChatRole.USER, "hi")), config = cfg)).toList()
                }
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { delay(180) }
            job.cancel()
            job.join()
            val elapsed = System.currentTimeMillis() - t0
            assertTrue("Canceled SSE call must terminate quickly (< 2500ms), took ${elapsed}ms", elapsed < 2_500L)

            // Verify markThreadStopped transitions RUNNING -> STOPPED and preserves partial text
            val cpStore = InMemoryCheckpointStore()
            val engine = AgentGraphEngine({ MockLlmClient() }, { LlmConfig(ModelProviderType.MOCK) }, ToolRegistry(), cpStore, InMemoryTraceStore())
            cpStore.saveCheckpoint(
                CheckpointRecord(
                    threadId = "t-stop",
                    checkpointId = "cp-1",
                    parentCheckpointId = null,
                    state = AgentGraphState(
                        threadId = "t-stop",
                        traceId = "tr-stop",
                        userPrompt = "Write an essay",
                        messages = listOf(ChatMessage("u1", ChatRole.USER, "Write an essay")),
                        status = GraphRunStatus.RUNNING
                    ),
                    status = GraphRunStatus.RUNNING
                )
            )
            val stopped = engine.markThreadStopped("t-stop", partialAssistantText = "Once upon a time", partialThinking = "Drafting intro")
            assertNotNull(stopped)
            assertEquals(GraphRunStatus.STOPPED, stopped!!.status)
            val lastMsg = stopped.messages.last()
            assertEquals(ChatRole.ASSISTANT, lastMsg.role)
            assertTrue(lastMsg.content.contains("Once upon a time"))
            assertTrue(lastMsg.content.contains("*(stopped)*"))
            assertEquals("Drafting intro", lastMsg.thinking)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun bug3_nativeAnthropicClientAndOpenAiXmlToolFallbackWorkEndToEnd() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // Part A: Native Anthropic Messages API SSE streaming with thinking_delta + tool_use input_json_delta
            val anthropicSse = buildString {
                appendLine("event: message_start")
                appendLine("""data: {"type":"message_start","message":{"usage":{"input_tokens":120}}}""")
                appendLine()
                appendLine("event: content_block_start")
                appendLine("""data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""")
                appendLine()
                appendLine("event: content_block_delta")
                appendLine("""data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Inspecting file"}}""")
                appendLine()
                appendLine("event: content_block_start")
                appendLine("""data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_1","name":"file_read","input":{}}}""")
                appendLine()
                appendLine("event: content_block_delta")
                appendLine("""data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"a.kt\"}"}}""")
                appendLine()
                appendLine("event: message_delta")
                appendLine("""data: {"type":"message_delta","usage":{"output_tokens":45}}""")
                appendLine()
                appendLine("event: message_stop")
                appendLine("""data: {"type":"message_stop"}""")
                appendLine()
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(anthropicSse)
            )

            val anthClient = AnthropicMessagesClient()
            val anthCfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "sk-ant-test-123",
                modelName = "claude-sonnet-4-20250514",
                activeCloudPresetId = "anthropic"
            )
            val fileReadDef = ToolDefinition("file_read", "Read file", ToolCategory.FILES, ToolRiskLevel.READ_ONLY)
            val anthChunks = anthClient.streamGenerate(
                LlmRequest(
                    messages = listOf(
                        ChatMessage("s1", ChatRole.SYSTEM, "Be concise."),
                        ChatMessage("u1", ChatRole.USER, "Read a.kt")
                    ),
                    tools = listOf(fileReadDef),
                    config = anthCfg
                )
            ).toList()

            val anthReq = server.takeRequest()
            assertEquals("/v1/messages", anthReq.path)
            assertEquals("sk-ant-test-123", anthReq.getHeader("x-api-key"))
            assertEquals(AnthropicMessagesClient.ANTHROPIC_VERSION, anthReq.getHeader("anthropic-version"))
            val anthFinal = anthChunks.last().finalResponse!!
            assertEquals("Inspecting file", anthFinal.thinking)
            assertEquals(1, anthFinal.toolCalls.size)
            assertEquals("file_read", anthFinal.toolCalls.first().name)
            assertTrue(anthFinal.toolCalls.first().argumentsJson.contains("a.kt"))
            assertEquals(120, anthFinal.promptTokens)
            assertEquals(45, anthFinal.completionTokens)

            // Part B: OpenAiCompatibleClient HTTP 400 "tools not supported" -> same-model XML <tool_call> retry!
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"error":{"message":"No endpoints found that support tool use for google/gemma-3-27b-it:free"}}""")
            )
            val xmlFallbackSse = buildString {
                appendLine("""data: {"choices":[{"delta":{"content":"<tool_call>{\"name\":\"file_read\",\"arguments\":{\"path\":\"b.kt\"}}</tool_call>"}}]}""")
                appendLine()
                appendLine("""data: {"choices":[],"usage":{"prompt_tokens":80,"completion_tokens":20}}""")
                appendLine()
                appendLine("data: [DONE]")
                appendLine()
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(xmlFallbackSse)
            )

            val openAiClient = OpenAiCompatibleClient()
            val freeCfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                apiKey = "sk-or-v1-test",
                modelName = "google/gemma-3-27b-it:free"
            )
            val fallbackChunks = openAiClient.streamGenerate(
                LlmRequest(
                    messages = listOf(ChatMessage("u1", ChatRole.USER, "Read b.kt")),
                    tools = listOf(fileReadDef),
                    config = freeCfg
                )
            ).toList()

            val firstReqBody = server.takeRequest().body.readUtf8()
            val retryReqBody = server.takeRequest().body.readUtf8()
            assertTrue("First attempt should include native tools", firstReqBody.contains("\"tools\""))
            assertTrue("First attempt should request stream_options", firstReqBody.contains("include_usage"))
            assertFalse("XML fallback retry must omit native tools array", retryReqBody.contains("\"tool_choice\""))
            assertTrue("XML fallback retry must inject XML tool instructions", retryReqBody.contains("<tool_call>"))

            val fbFinal = fallbackChunks.last().finalResponse!!
            assertEquals("Expected 1 XML tool call; got content='${fbFinal.content}' provider='${fbFinal.providerName}'", 1, fbFinal.toolCalls.size)
            assertEquals("file_read", fbFinal.toolCalls.first().name)
            assertTrue(fbFinal.toolCalls.first().argumentsJson.contains("b.kt"))
            assertEquals(80, fbFinal.promptTokens)
            assertEquals(20, fbFinal.completionTokens)

            // Part C: FailoverLlmClient treats tool-unsupported errors as failover-worthy if XML fallback also fails
            assertTrue(FailoverLlmClient.isFailoverWorthy(IllegalStateException("HTTP 400: model does not support tools")))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun bug4_multiAgentPersistsParentHistoryDecomposesWithLlmAndResumesHitlCoordinated() = runTest {
        val ws = Files.createTempDirectory("la_v144_team_").toFile()
        try {
            val fm = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply {
                registerAll(createFileTools(fm))
                registerAll(createTerminalTools(TerminalSessionManager(null, ws)))
            }
            val cpStore = InMemoryCheckpointStore()
            val traceStore = InMemoryTraceStore()

            // Seed prior turn on parent thread to verify Team mode preserves history
            cpStore.saveCheckpoint(
                CheckpointRecord(
                    threadId = "team-parent",
                    checkpointId = "cp-prior",
                    parentCheckpointId = null,
                    state = AgentGraphState(
                        threadId = "team-parent",
                        traceId = "tr-prior",
                        userPrompt = "Prior question",
                        messages = listOf(
                            ChatMessage("u0", ChatRole.USER, "Prior question"),
                            ChatMessage("a0", ChatRole.ASSISTANT, "Prior answer")
                        ),
                        status = GraphRunStatus.COMPLETED
                    ),
                    status = GraphRunStatus.COMPLETED
                )
            )

            val sawFocusedFileBrief = AtomicInteger(0)
            val sawFocusedTermBrief = AtomicInteger(0)
            val mock = MockLlmClient { req ->
                val sys = req.messages.firstOrNull()?.content.orEmpty()
                val usr = req.messages.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty()
                val hasToolResult = req.messages.any { it.role == ChatRole.TOOL }
                when {
                    sys.contains("Team Task Decomposer") -> LlmResponse(
                        """{"assignments":[{"role":"FILE_RAG","subPrompt":"Create report.txt via file_write"},{"role":"TERMINAL_CODE","subPrompt":"Run calc 6*7"}]}"""
                    )
                    sys.contains("Multi-Agent Supervisor") -> LlmResponse(
                        "Synthesized Team Outcome: created report.txt and computed 6*7 = 42."
                    )
                    usr.contains("Create report.txt") -> {
                        sawFocusedFileBrief.incrementAndGet()
                        if (!hasToolResult) LlmResponse("", listOf(ToolCallRequest("fw1", "file_write", """{"path":"report.txt","content":"hello team"}""")))
                        else LlmResponse("Created report.txt cleanly.")
                    }
                    usr.contains("Run calc 6*7") -> {
                        sawFocusedTermBrief.incrementAndGet()
                        LlmResponse("Computed 42.")
                    }
                    else -> LlmResponse("Done.")
                }
            }

            val engine = AgentGraphEngine({ mock }, { LlmConfig(ModelProviderType.OPENAI_COMPATIBLE, modelName = "cloud-test") }, registry, cpStore, traceStore, workspaceDir = ws, fileAccessManager = fm)
            val coordinator = MultiAgentCoordinator(
                graphEngine = engine,
                traceStore = traceStore,
                llmConfigProvider = { LlmConfig(ModelProviderType.OPENAI_COMPATIBLE, modelName = "cloud-test") },
                llmClientProvider = { mock }
            )

            // Run in SANDBOXED mode so file_write triggers a Team HITL pause!
            val firstEvents = coordinator.runTeam(
                parentThreadId = "team-parent",
                userPrompt = "Write report.txt and calculate 6*7",
                policy = PermissionPolicy(mode = PermissionMode.SANDBOXED)
            ).toList()

            assertTrue("Hybrid decomposer must deliver focused FILE_RAG brief", sawFocusedFileBrief.get() >= 1)
            assertTrue("Hybrid decomposer must deliver focused TERMINAL_CODE brief", sawFocusedTermBrief.get() >= 1)

            val approval = firstEvents.filterIsInstance<GraphStreamEvent.ApprovalRequired>().single().approval
            assertEquals("Parent approval must point to parent threadId", "team-parent", approval.threadId)
            val pausedParent = engine.getLatestState("team-parent")
            assertNotNull(pausedParent?.pendingTeamSession)

            // Approve via parent-coordinated resumeTeamApproval -> completes child, merges ALL workers, persists parent history!
            val resumedEvents = coordinator.resumeTeamApproval(
                parentThreadId = "team-parent",
                approvalDecision = ApprovalDecision(approval.approvalId, approved = true, actorId = "local-owner"),
                actorId = "local-owner"
            ).toList()

            val completed = resumedEvents.filterIsInstance<GraphStreamEvent.RunCompleted>().single()
            assertTrue(completed.state.finalAnswer.orEmpty().contains("Synthesized Team Outcome"))
            assertTrue(File(ws, "report.txt").exists())

            val savedParent = engine.getLatestState("team-parent")!!
            assertEquals(GraphRunStatus.COMPLETED, savedParent.status)
            assertNull(savedParent.pendingTeamSession)
            assertTrue("Prior history must be preserved on parent thread", savedParent.messages.any { it.content == "Prior question" })
            assertTrue("New team synthesis must be persisted on parent thread", savedParent.messages.any { it.content.contains("Synthesized Team Outcome") })
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun bug5_hitlResumePreservesOriginalLlmConfigOverride() = runTest {
        val cpStore = InMemoryCheckpointStore()
        val registry = ToolRegistry()
        registry.register(
            object : AgentTool {
                override val definition = ToolDefinition("write_item", "write", ToolCategory.FILES, ToolRiskLevel.WRITE_LOCAL)
                override suspend fun execute(argumentsJson: String, context: ToolExecutionContext) = ToolResult(true, "saved")
            }
        )
        val seenModels = mutableListOf<String>()
        val mock = MockLlmClient { req ->
            seenModels.add(req.config.modelName)
            if (req.messages.none { it.role == ChatRole.TOOL }) {
                LlmResponse("", listOf(ToolCallRequest("w1", "write_item", "{}")))
            } else {
                LlmResponse("Done with ${req.config.modelName}")
            }
        }
        val engine = AgentGraphEngine(
            llmClientProvider = { mock },
            llmConfigProvider = { LlmConfig(ModelProviderType.MOCK, modelName = "default-model") },
            toolRegistry = registry,
            checkpointStore = cpStore,
            traceStore = InMemoryTraceStore()
        )
        val overrideCfg = LlmConfig(ModelProviderType.MOCK, modelName = "pinned-override-model")
        val first = engine.startRun("t-ovr", "write it", PermissionPolicy(mode = PermissionMode.SANDBOXED), llmConfigOverride = overrideCfg).toList()
        val approval = first.filterIsInstance<GraphStreamEvent.ApprovalRequired>().single().approval

        val resumed = engine.resumeRun("t-ovr", ApprovalDecision(approval.approvalId, approved = true)).toList()
        val completed = resumed.filterIsInstance<GraphStreamEvent.RunCompleted>().single()
        assertEquals(listOf("pinned-override-model", "pinned-override-model"), seenModels)
        assertTrue(completed.state.finalAnswer.orEmpty().contains("pinned-override-model"))
    }

    @Test
    fun bug6_browserControllerAwaitsPageFinishedAndEscapesMultilineJsSafely() = runTest {
        val controller = BrowserController()
        val executedScripts = mutableListOf<String>()
        var pageFinishedBeforeNavigateReturned = false

        controller.delegate = object : BrowserBridgeDelegate {
            override fun loadUrl(url: String) {
                // Simulate async WebView finish callback on the same test scheduler clock
                launch {
                    delay(60)
                    pageFinishedBeforeNavigateReturned = true
                    controller.onPageFinished(url, "Loaded Title")
                }
            }
            override suspend fun evaluateJs(script: String): String {
                executedScripts.add(script)
                return "\"FILLED:bio\""
            }
            override fun goBack() {}
            override fun reload() {}
        }

        val navRes = controller.navigate("https://example.com/docs", PermissionPolicy(mode = PermissionMode.UNRESTRICTED))
        assertTrue(navRes.isSuccess)
        assertTrue("navigate() must await onPageFinished before returning", pageFinishedBeforeNavigateReturned)
        assertTrue(navRes.getOrThrow().contains("page loaded"))

        // Multi-line text with single quotes, double quotes, and backslashes must serialize safely as JSON string literal
        val fillRes = controller.fillInput("textarea[name='bio']", "Line 1 'quote'\nLine 2 \"double\" \\slash")
        assertTrue(fillRes.isSuccess)
        val js = executedScripts.last()
        assertTrue("Newlines must be JSON-escaped as \\n inside JS literal", js.contains("\\n"))
        assertFalse("Raw unescaped newline must not break JS string literal", js.contains("Line 1 'quote'\nLine 2"))
    }

    @Test
    fun bug7_mcpClientSendsAuthHeaderParsesSseAndReportsServerHealth() = runTest {
        val okServer = MockWebServer()
        val failingServer = MockWebServer()
        okServer.start()
        failingServer.start()
        try {
            // OK server responds with Streamable HTTP SSE-framed JSON-RPC (initialize -> notifications/initialized -> tools/list)
            okServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"protocolVersion\":\"2025-03-26\"}}\n\n")
            )
            okServer.enqueue(MockResponse().setResponseCode(202).setBody(""))
            okServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"jsonrpc":"2.0","id":"2","result":{"tools":[{"name":"search_tickets","description":"Search issues","inputSchema":{"type":"object","properties":{}}}]}}""")
            )
            // Failing server returns HTTP 500
            failingServer.enqueue(MockResponse().setResponseCode(500).setBody("Internal MCP Crash"))

            val cfgStore = InMemoryMcpServerConfigStore()
            cfgStore.upsertServer(McpServerConfig("remote_ok", "Remote OK", "HTTP", okServer.url("/mcp").toString(), true, authHeader = "secret-token-99"))
            cfgStore.upsertServer(McpServerConfig("remote_bad", "Remote Bad", "HTTP", failingServer.url("/mcp").toString(), true, authHeader = "X-Custom-Key: abc"))

            val registry = ToolRegistry()
            val manager = McpClientManager(LocalMcpServer(InMemoryNotesTasksStore()), cfgStore, registry)
            val discovered = manager.refreshAndRegisterAll()

            // Verify Authorization: Bearer header was sent to okServer
            val initReq = okServer.takeRequest()
            assertEquals("Bearer secret-token-99", initReq.getHeader("Authorization"))
            assertTrue("Should discover remote SSE MCP tool", "mcp_remote_ok_search_tickets" in discovered)

            // Verify custom header was sent to failingServer and error was recorded in serverHealth()
            val badReq = failingServer.takeRequest()
            assertEquals("abc", badReq.getHeader("X-Custom-Key"))
            val health = manager.serverHealth()
            assertTrue(health["remote_ok"]?.ok == true)
            assertEquals(1, health["remote_ok"]?.toolCount)
            assertEquals(false, health["remote_bad"]?.ok)
            assertTrue(health["remote_bad"]?.lastError.orEmpty().contains("500"))
        } finally {
            okServer.shutdown()
            failingServer.shutdown()
        }
    }
}
