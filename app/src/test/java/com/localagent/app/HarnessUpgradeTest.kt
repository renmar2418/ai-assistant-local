package com.localagent.app

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsDecision
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.llm.*
import com.localagent.app.core.model.*
import com.localagent.app.core.storage.InMemoryCheckpointStore
import com.localagent.app.core.storage.InMemoryTraceStore
import com.localagent.app.core.tools.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HarnessUpgradeTest {

    @Test
    fun streamTagParserSplitsThinkProseAndToolCallWithoutLeakage() {
        val raw = "<think>Check workspace first</think>I will inspect the file.\n<tool_call>{\"name\":\"file_read\",\"arguments\":{\"path\":\"a.kt\"}}</tool_call>"
        val parser = StreamTagParser()
        val prose = StringBuilder()
        val think = StringBuilder()
        val drafted = mutableListOf<String?>()

        // Feed 2 chars at a time to stress-test split tag boundaries!
        for (i in raw.indices step 2) {
            val piece = raw.substring(i, minOf(i + 2, raw.length))
            for (ev in parser.push(piece)) {
                when (ev) {
                    is ParsedStreamChunk.ProseDelta -> prose.append(ev.text)
                    is ParsedStreamChunk.ThinkingDelta -> think.append(ev.text)
                    is ParsedStreamChunk.ToolCallDrafting -> drafted.add(ev.toolName)
                }
            }
        }
        for (ev in parser.finish()) {
            when (ev) {
                is ParsedStreamChunk.ProseDelta -> prose.append(ev.text)
                is ParsedStreamChunk.ThinkingDelta -> think.append(ev.text)
                is ParsedStreamChunk.ToolCallDrafting -> drafted.add(ev.toolName)
            }
        }

        assertEquals("Check workspace first", think.toString().trim())
        assertEquals("I will inspect the file.", prose.toString().trim())
        assertFalse("Prose must never contain <tool_call>", prose.toString().contains("<tool_call>"))
        assertFalse("Prose must never contain <think>", prose.toString().contains("<think>"))
        assertTrue("Drafting should detect tool name live", "file_read" in drafted)
    }

    @Test
    fun toolSchemaParserRepairsMalformedJsonAndBuildsCompactSignaturesAndGbnf() {
        val broken = """<tool_call>{name:"file_read", arguments:{"path":"welcome.md",}}</tool_call>"""
        val (_, calls) = ToolSchemaParser.extractToolCalls(broken, setOf("file_read"))
        assertEquals(1, calls.size)
        assertEquals("file_read", calls.first().name)
        assertTrue(calls.first().argumentsJson.contains("welcome.md"))

        val truncated = """<tool_call>{"name":"file_list","arguments":{"path":"src""""
        val (_, truncCalls) = ToolSchemaParser.extractToolCalls(truncated, setOf("file_list"))
        assertEquals(1, truncCalls.size)
        assertEquals("file_list", truncCalls.first().name)

        val def = ToolDefinition(
            name = "file_read",
            description = "Read file lines",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"},"startLine":{"type":"integer"}},"required":["path"]}"""
        )
        val compact = ToolSchemaParser.buildCompactToolPrompt(listOf(def), ultraCompact = true)
        assertTrue(compact.contains("file_read(path:string, startLine?:integer)"))

        val grammar = ToolSchemaParser.buildToolCallGbnfGrammar(listOf("file_read", "file_edit"))
        assertTrue(grammar.contains("\\\"file_read\\\""))
        assertTrue(grammar.contains("root ::="))
    }

    @Test
    fun llamaCppPromptPreservesAssistantToolCallsAcrossMultiTurnHistory() {
        val toolCall = ToolCallRequest("tc1", "file_list", """{"path":"."}""", "k1")
        val msgs = listOf(
            ChatMessage("s1", ChatRole.SYSTEM, "You are a harness."),
            ChatMessage("u1", ChatRole.USER, "Check my workspace"),
            ChatMessage("a1", ChatRole.ASSISTANT, "", toolCalls = listOf(toolCall)),
            ChatMessage("t1", ChatRole.TOOL, "[FILE] welcome.md", toolCallId = "tc1", toolName = "file_list")
        )
        val prompt = LlamaCppClient.formatChatPrompt(msgs, emptyList(), "qwen2.5-3b-instruct")
        assertTrue("Multi-turn prompt must re-serialize assistant <tool_call>", prompt.contains("<tool_call>"))
        assertTrue(prompt.contains("\"name\":\"file_list\""))
        assertTrue(prompt.contains("<tool_response name=\"file_list\">"))
        // Only one system block at the top (no duplicate system turns)
        assertEquals(1, Regex("<\\|im_start\\|>system").findAll(prompt).count())
    }

    @Test
    fun semanticToolRouterAttachesToolsForNaturalNonKeywordPrompts() {
        val tools = listOf(
            ToolDefinition("file_list", "List files and directories in workspace", ToolCategory.FILES, ToolRiskLevel.READ_ONLY),
            ToolDefinition("file_read", "Read UTF-8 file contents with line numbers", ToolCategory.FILES, ToolRiskLevel.READ_ONLY),
            ToolDefinition("browser_open", "Navigate built-in browser to a webpage", ToolCategory.BROWSER, ToolRiskLevel.NETWORK_READ),
            ToolDefinition("update_plan", "Track multi-step checklist", ToolCategory.HARNESS, ToolRiskLevel.READ_ONLY)
        )
        // Natural prompt without literal keywords like "file" or "ls"
        val selected = ContextEngineer.selectToolsForPrompt(
            prompt = "Inspect MainActivity and check what needs refactoring",
            history = emptyList(),
            enabledTools = tools,
            policy = PermissionPolicy(smartContextEnabled = true, executionStyle = ExecutionStyle.AUTO),
            isCompactTier = true
        )
        val names = selected.map { it.name }.toSet()
        assertTrue("Substantive prompt should still receive core/semantic tools", "file_read" in names)
        assertTrue("update_plan" in names)
    }

    @Test
    fun tokenBudgetSpillsLargeToolOutputsAndPreservesAtomicToolCallPairs() {
        val scratchDir = Files.createTempDirectory("la_scratch_").toFile()
        try {
            val huge = (1..200).joinToString("\n") { "Line $it: some long diagnostic output line with details" }
            val truncated = TokenBudgetManager.truncateToolOutputWithSpill(huge, "tc-99", maxChars = 600, scratchDir = scratchDir)
            assertTrue(truncated.length < huge.length)
            assertTrue(truncated.contains(".harness/scratch/tool_tc-99.txt"))
            assertTrue(File(scratchDir, "tool_tc-99.txt").exists())

            // Verify atomic pair compaction never leaves an orphaned ChatRole.TOOL message
            val messages = mutableListOf(ChatMessage("sys", ChatRole.SYSTEM, "System"))
            for (i in 1..10) {
                val tc = ToolCallRequest("tc-$i", "file_read", """{"path":"f$i.kt"}""", "k$i")
                messages.add(ChatMessage("u-$i", ChatRole.USER, "Read f$i.kt " + "detail ".repeat(15)))
                messages.add(ChatMessage("a-$i", ChatRole.ASSISTANT, "", toolCalls = listOf(tc)))
                messages.add(ChatMessage("t-$i", ChatRole.TOOL, "Result for f$i " + "data ".repeat(20), toolCallId = "tc-$i", toolName = "file_read"))
                messages.add(ChatMessage("af-$i", ChatRole.ASSISTANT, "Done with f$i"))
            }
            val compacted = TokenBudgetManager.compactMessages(messages, tokenBudget = 320)
            val nonSys = compacted.filter { it.role != ChatRole.SYSTEM }
            for (idx in nonSys.indices) {
                if (nonSys[idx].role == ChatRole.TOOL) {
                    assertTrue("TOOL message at $idx must never be first after compaction", idx > 0)
                    val prev = nonSys[idx - 1]
                    assertTrue(
                        "TOOL message must follow ASSISTANT(toolCalls) or another TOOL",
                        (prev.role == ChatRole.ASSISTANT && prev.toolCalls.isNotEmpty()) || prev.role == ChatRole.TOOL
                    )
                }
            }
        } finally {
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun openAiClientStreamsSseReasoningProseAndIncrementalToolCalls() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val sseBody = buildString {
                appendLine("""data: {"choices":[{"delta":{"reasoning_content":"Checking files"}}]}""")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"content":"Let me "}}]}""")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"content":"check."}}]}""")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"file_list","arguments":"{\"path\":"}}]}}]}""")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\".\"}"}}]}}]}""")
                appendLine()
                appendLine("data: [DONE]")
                appendLine()
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody)
            )

            val client = OpenAiCompatibleClient()
            val chunks = client.streamGenerate(
                LlmRequest(
                    messages = listOf(ChatMessage("u1", ChatRole.USER, "list")),
                    config = LlmConfig(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = server.url("/v1").toString().trimEnd('/'),
                        modelName = "deepseek-r1"
                    )
                )
            ).toList()

            val thinkingJoined = chunks.joinToString("") { it.thinkingDelta }
            val proseJoined = chunks.joinToString("") { it.delta }
            val finalResp = chunks.last().finalResponse!!

            assertEquals("Checking files", thinkingJoined)
            assertEquals("Let me check.", proseJoined)
            assertEquals("Checking files", finalResp.thinking)
            assertEquals(1, finalResp.toolCalls.size)
            assertEquals("file_list", finalResp.toolCalls.first().name)
            assertEquals("""{"path":"."}""", finalResp.toolCalls.first().argumentsJson)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun surgicalFileToolsSupportLineRangesAmbiguityGuardDiffsGlobAndSessionApproval() = runTest {
        val ws = Files.createTempDirectory("la_surg_").toFile()
        try {
            File(ws, "src").mkdirs()
            val sample = File(ws, "src/App.kt")
            sample.writeText("line1\nval x = 1\nval x = 1\nline4\n")

            val fm = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply { registerAll(createFileTools(fm)) }
            val ctx = ToolExecutionContext("t1", PermissionPolicy(mode = PermissionMode.UNRESTRICTED))

            // 1) Line-ranged numbered file_read
            val readRes = registry.get("file_read")!!.execute("""{"path":"src/App.kt","startLine":2,"endLine":3}""", ctx)
            assertTrue(readRes.success)
            assertTrue(readRes.output.contains("2: val x = 1"))
            assertTrue(readRes.output.contains("3: val x = 1"))
            assertFalse(readRes.output.contains("1: line1"))

            // 2) file_edit rejects ambiguous multiple matches unless replaceAll=true
            val ambig = registry.get("file_edit")!!.execute("""{"path":"src/App.kt","target":"val x = 1","replacement":"val x = 2"}""", ctx)
            assertFalse(ambig.success)
            assertTrue(ambig.errorMessage!!.contains("multiple"))

            // 3) Unique surgical edit produces unified diff
            val editOk = registry.get("file_edit")!!.execute("""{"path":"src/App.kt","target":"line1\nval x = 1","replacement":"line1\nval x = 99"}""", ctx)
            assertTrue(editOk.success)
            assertNotNull(editOk.diffPreview)
            assertTrue(editOk.diffPreview!!.contains("-val x = 1"))
            assertTrue(editOk.diffPreview!!.contains("+val x = 99"))

            // 4) file_glob finds nested Kotlin file
            val globRes = registry.get("file_glob")!!.execute("""{"pattern":"**/*.kt"}""", ctx)
            assertTrue(globRes.success)
            assertTrue(globRes.output.contains("src/App.kt"))

            // 5) ControlsNode computes pre-approval diff & honors sessionAllowedTools
            val controls = ControlsNode(registry, fm)
            val editCall = ToolCallRequest("tc-e1", "file_edit", """{"path":"src/App.kt","target":"line4","replacement":"line4_new"}""", "k-e1")
            val state = AgentGraphState("t1", "tr1", "edit", policy = PermissionPolicy(mode = PermissionMode.SANDBOXED))
            val d1 = controls.evaluate(state, editCall)
            assertTrue(d1 is ControlsDecision.RequireApproval)
            val apr = (d1 as ControlsDecision.RequireApproval).approval
            assertNotNull("Approval card should include pre-approval unified diff", apr.diffPreview)
            assertTrue(apr.diffPreview!!.contains("+line4_new"))

            val d2 = controls.evaluate(state.copy(sessionAllowedTools = setOf("file_edit")), editCall)
            assertTrue("Session-allowed non-destructive tool must auto-allow", d2 is ControlsDecision.Allow)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun harnessMetaToolsUpdatePlanSaveMemoryAndAskUserCleanly() = runTest {
        val ws = Files.createTempDirectory("la_meta_").toFile()
        try {
            val cpStore = InMemoryCheckpointStore()
            val traceStore = InMemoryTraceStore()
            val registry = ToolRegistry()
            lateinit var engine: AgentGraphEngine
            val mock = MockLlmClient { req ->
                val toolCount = req.messages.count { it.role == ChatRole.TOOL }
                when (toolCount) {
                    0 -> LlmResponse(
                        content = "",
                        toolCalls = listOf(
                            ToolCallRequest(
                                "tc-plan",
                                "update_plan",
                                """{"goal":"Ship harness","steps":[{"id":"s1","title":"Inspect","status":"IN_PROGRESS"},{"id":"s2","title":"Verify","status":"PENDING"}]}""",
                                "k-plan"
                            )
                        )
                    )
                    1 -> LlmResponse(
                        content = "",
                        toolCalls = listOf(
                            ToolCallRequest("tc-mem", "memory_save", """{"entry":"Always run gradlew testDebugUnitTest"}""", "k-mem")
                        )
                    )
                    else -> LlmResponse("All done.")
                }
            }
            engine = AgentGraphEngine({ mock }, { LlmConfig(ModelProviderType.MOCK) }, registry, cpStore, traceStore, workspaceDir = ws)
            registry.registerAll(createHarnessMetaTools(ws) { engine })

            val events = engine.startRun("t-meta", "plan and remember", PermissionPolicy(mode = PermissionMode.UNRESTRICTED)).toList()
            assertTrue(events.any { it is GraphStreamEvent.PlanUpdated })
            assertTrue(events.any { it is GraphStreamEvent.RunCompleted })
            assertTrue(File(ws, ".harness/memory.md").exists())

            val sysPrompt = HarnessPromptBuilder.buildSystemPrompt(
                state = engine.getLatestState("t-meta")!!,
                config = LlmConfig(ModelProviderType.OPENAI_COMPATIBLE, contextLength = 32768),
                workspaceDir = ws
            )
            assertTrue("Saved memory must be injected into future system prompts", sysPrompt.contains("Always run gradlew testDebugUnitTest"))
        } finally {
            ws.deleteRecursively()
        }
    }
}
