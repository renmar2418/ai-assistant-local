package com.pocket.app

import com.pocket.app.core.graph.AgentGraphEngine
import com.pocket.app.core.graph.ControlsDecision
import com.pocket.app.core.graph.ControlsNode
import com.pocket.app.core.graph.VerifyNode
import com.pocket.app.core.guardrails.HookEngine
import com.pocket.app.core.llm.*
import com.pocket.app.core.model.*
import com.pocket.app.core.multiagent.MultiAgentCoordinator
import com.pocket.app.core.skills.SkillEngine
import com.pocket.app.core.storage.InMemoryCheckpointStore
import com.pocket.app.core.storage.InMemoryTraceStore
import com.pocket.app.core.tools.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive verification suite for the v1.4.3 12-Component AI Agent Harness Upgrade:
 * - Track A: Terminal sandbox containment, metacharacter blocking, on-device Rhino JS `code_exec`, scratch GC
 * - Track B: Pre-completion verification gate, deterministic JSON/XML syntax hooks, plan autoAdvance fix, graceful budget wind-down
 * - Track C: KV-cache-stable prompt layout, deduplicated/searchable/prunable memory, intra-turn masking, structured compaction, skill frontmatter
 * - Track D: Subagent recursion depth guard + Multi-Agent LLM supervisor synthesis
 */
class V143TwelveComponentHarnessTest {

    @Test
    fun trackA_terminalSandboxBlocksMetacharactersAndPathEscapes() = runTest {
        val ws = Files.createTempDirectory("la_v143_term_").toFile()
        try {
            File(ws, "hello.txt").writeText("workspace secret")
            val terminal = TerminalSessionManager(context = null, workspaceDir = ws)

            // Safe utility allowlist must reject shell chaining, pipes, subshells, and traversal
            assertTrue(TerminalSessionManager.isSafeUtilityCommand("ls"))
            assertTrue(TerminalSessionManager.isSafeUtilityCommand("cat hello.txt"))
            assertTrue(TerminalSessionManager.isSafeUtilityCommand("calc (12 + 8) * 5"))
            assertFalse(TerminalSessionManager.isSafeUtilityCommand("ls && rm -rf /"))
            assertFalse(TerminalSessionManager.isSafeUtilityCommand("cat hello.txt; whoami"))
            assertFalse(TerminalSessionManager.isSafeUtilityCommand("cat hello.txt | sh"))
            assertFalse(TerminalSessionManager.isSafeUtilityCommand("ls \$(id)"))
            assertFalse(TerminalSessionManager.isSafeUtilityCommand("cat ../../etc/passwd"))
            assertFalse(TerminalSessionManager.isSafeUtilityCommand("ls /etc"))

            // ControlsNode Balanced mode must require approval for chained command
            val registry = ToolRegistry().apply { registerAll(createTerminalTools(terminal)) }
            val state = AgentGraphState("t-term", "tr-1", "list", policy = PermissionPolicy(mode = PermissionMode.BALANCED))
            val chainedDecision = ControlsNode(registry).evaluate(
                state,
                ToolCallRequest("c1", "terminal_exec", """{"command":"ls && echo pwned"}""")
            )
            assertTrue("Chained command must require HITL approval in Balanced mode", chainedDecision is ControlsDecision.RequireApproval)

            // Built-in `cd ..` and `cat ../...` cannot escape workspaceDir
            val (cdOk, cdMsg) = terminal.runCommand("cd ..", source = "agent", allowOutsideWorkspace = false)
            assertFalse(cdOk)
            assertTrue(cdMsg.contains("Blocked", ignoreCase = true))

            val (catOk, catMsg) = terminal.runCommand("cat ../outside.txt", source = "agent", allowOutsideWorkspace = false)
            assertFalse(catOk)
            assertTrue(catMsg.contains("Blocked", ignoreCase = true))

            // Valid in-workspace read still succeeds
            val (ok, out) = terminal.runCommand("cat hello.txt", source = "agent", allowOutsideWorkspace = false)
            assertTrue(ok)
            assertEquals("workspace secret", out)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun trackA_sandboxedCodeExecRunsJsReadsWorkspaceAndBlocksEscapesAndInfiniteLoops() = runTest {
        val ws = Files.createTempDirectory("la_v143_js_").toFile()
        try {
            File(ws, "sales.csv").writeText("item,price\napple,10\nbanana,25\ncherry,15")
            val fm = FileAccessManager(context = null, workspaceDir = ws)
            val codeTool = createCodeExecutionTools(fm).single()

            // 1) Parse CSV from workspace and compute sum via ES6
            val script = """
                const rows = readWorkspaceFile("sales.csv").trim().split("\n").slice(1);
                const total = rows.reduce((acc, r) => acc + Number(r.split(",")[1]), 0);
                console.log("Items:", rows.length);
                total;
            """.trimIndent()
            val res = SandboxedJsRuntime.execute(script, fileAccessManager = fm)
            assertTrue("Expected success, got error: ${res.errorMessage}", res.success)
            assertEquals("Items: 3", res.stdout)
            assertEquals("50", res.returnValue)

            // 2) Path escape inside readWorkspaceFile is blocked by FileAccessManager
            val escapeFile = SandboxedJsRuntime.execute("""readWorkspaceFile("../../etc/passwd")""", fileAccessManager = fm)
            assertFalse("Workspace escape must fail", escapeFile.success)

            // 3) Java reflection / OS exec escape is blocked by ClassShutter + initSafeStandardObjects
            val javaEscape = SandboxedJsRuntime.execute("""java.lang.Runtime.getRuntime().exec("whoami")""", fileAccessManager = fm)
            assertFalse("Java reflection escape must fail", javaEscape.success)

            // 4) Infinite loop aborts deterministically via instruction limit
            val loopAbort = SandboxedJsRuntime.execute("while (true) {}", timeoutMs = 1_000L, maxInstructions = 25_000)
            assertFalse("Infinite loop must be aborted", loopAbort.success)
            assertTrue(
                "Error should mention instruction limit or timeout: ${loopAbort.errorMessage}",
                loopAbort.errorMessage.orEmpty().contains("instruction", ignoreCase = true) ||
                    loopAbort.errorMessage.orEmpty().contains("timed out", ignoreCase = true)
            )

            // 5) Balanced mode allows sandboxed `code_exec` without HITL; Sandboxed mode requires approval
            val registry = ToolRegistry().apply { register(codeTool) }
            val call = ToolCallRequest("js1", "code_exec", """{"code":"2 + 2"}""")
            val bal = ControlsNode(registry).evaluate(
                AgentGraphState("t-js", "tr-js", "calc", policy = PermissionPolicy(mode = PermissionMode.BALANCED)),
                call
            )
            assertTrue("Balanced mode should allow strictly sandboxed code_exec", bal is ControlsDecision.Allow)
            val sbx = ControlsNode(registry).evaluate(
                AgentGraphState("t-js", "tr-js", "calc", policy = PermissionPolicy(mode = PermissionMode.SANDBOXED)),
                call
            )
            assertTrue("Sandboxed mode should gate code_exec", sbx is ControlsDecision.RequireApproval)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun trackA_scratchGcPrunesOldAndExcessSpillFiles() {
        val scratch = Files.createTempDirectory("la_v143_scratch_").toFile()
        try {
            val now = System.currentTimeMillis()
            val oldFile = File(scratch, "tool_expired.txt").apply {
                writeText("old content")
                setLastModified(now - 10L * 24 * 60 * 60 * 1000L)
            }
            for (i in 1..6) {
                File(scratch, "tool_recent_$i.txt").apply {
                    writeText("x".repeat(100))
                    setLastModified(now - (6 - i) * 1000L)
                }
            }
            val removed = TokenBudgetManager.pruneScratchDir(scratch, maxFiles = 3, maxTotalBytes = 10_000L, nowMs = now)
            assertEquals("Should delete 1 expired + 3 excess oldest files", 4, removed)
            assertFalse(oldFile.exists())
            assertEquals(3, scratch.listFiles()?.size)
        } finally {
            scratch.deleteRecursively()
        }
    }

    @Test
    fun trackB_preCompletionGateCatchesBrokenJsonAndBouncesOnceToFix() = runTest {
        val ws = Files.createTempDirectory("la_v143_verify_").toFile()
        try {
            val fm = FileAccessManager(context = null, workspaceDir = ws)
            val hooks = HookEngine(ws)
            val registry = ToolRegistry().apply { registerAll(createFileTools(fm)) }
            val callNum = AtomicInteger(0)

            val mock = MockLlmClient { req ->
                when (callNum.incrementAndGet()) {
                    1 -> LlmResponse(
                        content = "",
                        toolCalls = listOf(ToolCallRequest("w1", "file_write", """{"path":"config.json","content":"{\"broken\": "}"""))
                    )
                    2 -> LlmResponse("All done, wrote config.json!") // Attempts to finish with invalid JSON!
                    3 -> {
                        // Must have received the Pre-Completion Verification bounce!
                        assertTrue(req.messages.any { it.content.contains("Pre-Completion Verification Gate") })
                        LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("w2", "file_write", """{"path":"config.json","content":"{\"ok\": true}"}"""))
                        )
                    }
                    else -> LlmResponse("Fixed config.json and verified valid JSON.")
                }
            }

            val engine = AgentGraphEngine(
                llmClientProvider = { mock },
                llmConfigProvider = { LlmConfig(ModelProviderType.MOCK) },
                toolRegistry = registry,
                checkpointStore = InMemoryCheckpointStore(),
                traceStore = InMemoryTraceStore(),
                controlsNode = ControlsNode(registry, fm, hooks),
                workspaceDir = ws,
                fileAccessManager = fm,
                hookEngine = hooks
            )

            val events = engine.startRun("t-verify", "write config.json", PermissionPolicy(mode = PermissionMode.UNRESTRICTED)).toList()
            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().single()
            assertEquals(1, completed.state.completionVerifyRetries)
            assertEquals("""{"ok": true}""", File(ws, "config.json").readText())
            assertTrue(events.filterIsInstance<GraphStreamEvent.SpanRecorded>().any { it.span.name == "verify_pre_completion" })
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun trackB_planBugFixPreservesAgentManagedStepsAndBumpsRevisionAndGracefulWindDownSynthesizes() = runTest {
        val ws = Files.createTempDirectory("la_v143_plan_").toFile()
        try {
            val fm = FileAccessManager(context = null, workspaceDir = ws)
            File(ws, "a.txt").writeText("hello")
            val registry = ToolRegistry().apply { registerAll(createFileTools(fm)) }
            lateinit var engine: AgentGraphEngine
            registry.registerAll(createHarnessMetaTools(ws, graphEngineProvider = { engine }))

            val stepTurn = AtomicInteger(0)
            val mock = MockLlmClient { req ->
                when (stepTurn.incrementAndGet()) {
                    1 -> LlmResponse(
                        "",
                        listOf(
                            ToolCallRequest(
                                "p1",
                                "update_plan",
                                """{"goal":"Refactor app","steps":[{"id":"s1","title":"Read a.txt","status":"IN_PROGRESS"},{"id":"s2","title":"Summarize","status":"PENDING"}]}"""
                            )
                        )
                    )
                    2 -> LlmResponse("", listOf(ToolCallRequest("r1", "file_read", """{"path":"a.txt"}""")))
                    3 -> {
                        // Budget wind-down should trigger here when maxSteps = 2!
                        assertTrue("Wind-down prompt should be injected", req.messages.any { it.content.contains("Harness Budget Wind-Down") })
                        assertTrue("Wind-down turn must strip tools", req.tools.isEmpty())
                        LlmResponse("Synthesized progress before budget ceiling: read a.txt cleanly.")
                    }
                    else -> LlmResponse("Done.")
                }
            }

            engine = AgentGraphEngine(
                llmClientProvider = { mock },
                llmConfigProvider = { LlmConfig(ModelProviderType.MOCK) },
                toolRegistry = registry,
                checkpointStore = InMemoryCheckpointStore(),
                traceStore = InMemoryTraceStore(),
                workspaceDir = ws,
                fileAccessManager = fm
            )

            val events = engine.startRun(
                "t-winddown",
                "refactor",
                PermissionPolicy(mode = PermissionMode.UNRESTRICTED, maxSteps = 2, gracefulBudgetWindDown = true)
            ).toList()

            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().single()
            assertTrue("Productive run at maxSteps should gracefully wind down instead of hard-failing", completed.state.budgetWindDownTriggered)
            assertTrue(completed.state.finalAnswer.orEmpty().contains("Synthesized progress"))
            // Verify VerifyNode did NOT blindly mark s1/s2 COMPLETED during agent-managed update_plan!
            assertEquals(PlanStepStatus.IN_PROGRESS, completed.state.plan?.steps?.first()?.status)
            assertEquals(PlanStepStatus.PENDING, completed.state.plan?.steps?.last()?.status)
            // Verify plan persisted to `.pocket/pocket/plans/t-winddown.md`
            assertTrue(File(com.pocket.app.core.storage.PocketPaths.forWorkspace(ws).plansDir, "t-winddown.md").exists())
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun trackC_kvCacheStablePromptRelevanceMemoryDeduplicationAndIntraTurnMasking() = runTest {
        val ws = Files.createTempDirectory("la_v143_mem_").toFile()
        try {
            File(ws, "AGENTS.md").writeText("# Rules\nAlways use micro versioning.")
            val cpStore = InMemoryCheckpointStore()
            val engine = AgentGraphEngine({ MockLlmClient() }, { LlmConfig(ModelProviderType.MOCK) }, ToolRegistry(), cpStore, InMemoryTraceStore(), workspaceDir = ws)
            val metaTools = createHarnessMetaTools(ws, graphEngineProvider = { engine }).associateBy { it.definition.name }
            val ctx = ToolExecutionContext("t-mem", PermissionPolicy(mode = PermissionMode.UNRESTRICTED))

            // 1) KV-cache check: buildEnvironmentSnapshot uses date-only (no HH:mm clock churn)
            val envSnap = HarnessPromptBuilder.buildEnvironmentSnapshot(PermissionPolicy(), ws, compact = false)
            assertTrue(envSnap.contains("Date:"))
            assertFalse("Must not include minute-precision HH:mm in pinned snapshot", Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}").containsMatchIn(envSnap))

            // 2) memory_save deduplication + category tag
            val r1 = metaTools["memory_save"]!!.execute("""{"entry":"Use Kotlin coroutines for IO","category":"pref"}""", ctx)
            assertTrue(r1.success)
            val rDup = metaTools["memory_save"]!!.execute("""{"entry":"Use Kotlin coroutines for IO","category":"pref"}""", ctx)
            assertTrue(rDup.output.contains("skipped duplicate", ignoreCase = true))

            // Add many filler bullets plus a specific target memory at the end
            for (i in 1..20) {
                metaTools["memory_save"]!!.execute("""{"entry":"Filler project note number $i about unrelated archival log entry $i"}""", ctx)
            }
            metaTools["memory_save"]!!.execute("""{"entry":"Micro versioning is locked to 1.4.3 and never 1.5.0","category":"project"}""", ctx)

            // Relevance-ranked memory loader must surface the matching newer memory even under tight maxChars!
            val memBlock = HarnessPromptBuilder.loadRelevantMemory(ws, query = "micro versioning locked", maxChars = 420)
            assertTrue("Relevant memory must not be truncated away: $memBlock", memBlock.contains("Micro versioning is locked"))

            // 3) memory_search & memory_forget
            val searchRes = metaTools["memory_search"]!!.execute("""{"query":"micro versioning"}""", ctx)
            assertTrue(searchRes.success)
            assertTrue(searchRes.output.contains("1.4.3"))

            val forgetRes = metaTools["memory_forget"]!!.execute("""{"query":"Kotlin coroutines"}""", ctx)
            assertTrue(forgetRes.success)
            assertTrue(forgetRes.output.contains("Removed 1"))
            assertFalse(com.pocket.app.core.storage.PocketPaths.forWorkspace(ws).memoryFile.readText().contains("Kotlin coroutines"))

            // 4) Intra-turn observation masking condenses old tool outputs inside a long single turn
            val longTurn = mutableListOf(ChatMessage("u1", ChatRole.USER, "Audit 5 files"))
            for (i in 1..5) {
                longTurn.add(ChatMessage("t$i", ChatRole.TOOL, "File: f$i.kt\n" + "line content ".repeat(120), toolName = "file_read"))
            }
            val masked = ContextEngineer.maskStaleToolObservations(longTurn, maxStaleChars = 400, keepRecentActiveToolOutputs = 2)
            val toolOutputs = masked.filter { it.role == ChatRole.TOOL }
            assertTrue("Oldest intra-turn tool output should be condensed", toolOutputs[0].content.startsWith("[Earlier step file_read summary"))
            assertTrue("Second intra-turn tool output should be condensed", toolOutputs[1].content.startsWith("[Earlier step file_read summary"))
            assertTrue("Third intra-turn tool output should be condensed", toolOutputs[2].content.startsWith("[Earlier step file_read summary"))
            assertFalse("Newest 2 active tool outputs must remain full detail", toolOutputs[3].content.startsWith("[Earlier step"))
            assertFalse("Newest 2 active tool outputs must remain full detail", toolOutputs[4].content.startsWith("[Earlier step"))

            // 5) Structured compaction preserves Goals, Modified Files, and Tools
            val history = listOf(
                ChatMessage("u1", ChatRole.USER, "Fix terminal sandbox"),
                ChatMessage("a1", ChatRole.ASSISTANT, "", toolCalls = listOf(ToolCallRequest("c1", "file_edit", "{}"))),
                ChatMessage("t1", ChatRole.TOOL, "Updated TerminalSessionManager.kt", toolCallId = "c1", toolName = "file_edit", diffPreview = "--- a/TerminalSessionManager.kt\n+++ b/TerminalSessionManager.kt\n@@ -1 +1 @@\n-old\n+new"),
                ChatMessage("a2", ChatRole.ASSISTANT, "Hardened resolveChild and blocked shell metacharacters. " + "details ".repeat(60)),
                ChatMessage("u2", ChatRole.USER, "Now run tests")
            )
            val summary = TokenBudgetManager.buildStructuredCompactionSummary(history, 500)
            assertTrue(summary.contains("Goals:"))
            assertTrue(summary.contains("TerminalSessionManager.kt"))
            assertTrue(summary.contains("file_edit×1"))

            // 6) SkillEngine parses allowed-tools, read-only, and model frontmatter
            val skillFile = File(ws, ".harness/skills/audit-only.md").apply {
                parentFile?.mkdirs()
                writeText(
                    """
                    ---
                    title: Audit Only
                    description: Strict read-only code audit
                    read-only: true
                    model: reasoning
                    allowed-tools: file_read, file_glob, file_search
                    ---
                    Inspect code only.
                    """.trimIndent()
                )
            }
            assertTrue(skillFile.exists())
            val resolved = SkillEngine(ws).resolveMultiPrompt("/audit-only check security")
            assertNotNull(resolved)
            assertTrue(resolved!!.readOnly)
            assertEquals("reasoning", resolved.preferredModel)
            assertEquals(setOf("file_read", "file_glob", "file_search"), resolved.allowedTools)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun trackD_subagentDepthGuardAndMultiAgentSupervisorSynthesis() = runTest {
        val ws = Files.createTempDirectory("la_v143_orch_").toFile()
        try {
            val cpStore = InMemoryCheckpointStore()
            val traceStore = InMemoryTraceStore()
            val registry = ToolRegistry()
            lateinit var engine: AgentGraphEngine
            registry.registerAll(createHarnessMetaTools(ws, graphEngineProvider = { engine }))

            // 1) Subagent depth guard prevents recursive delegate_subagent at MAX_SUBAGENT_DEPTH
            engine = AgentGraphEngine({ MockLlmClient() }, { LlmConfig(ModelProviderType.MOCK) }, registry, cpStore, traceStore, workspaceDir = ws)
            val deepState = AgentGraphState(
                threadId = "t-deep",
                traceId = "tr-deep",
                userPrompt = "subtask",
                subagentDepth = AgentGraphEngine.MAX_SUBAGENT_DEPTH
            )
            cpStore.saveCheckpoint(CheckpointRecord("t-deep", "cp-deep", null, deepState, GraphRunStatus.RUNNING))
            val delegateTool = registry.get("delegate_subagent")!!
            val depthResult = delegateTool.execute("""{"task":"spawn another subagent"}""", ToolExecutionContext("t-deep", PermissionPolicy()))
            assertFalse("Delegation at max depth must fail cleanly", depthResult.success)
            assertTrue(depthResult.errorMessage.orEmpty().contains("recursion depth limit", ignoreCase = true))

            // 2) MultiAgentCoordinator runs LLM supervisor synthesis when 2+ workers complete
            val synthClient = MockLlmClient { req ->
                val isSupervisor = req.messages.firstOrNull()?.content?.contains("Multi-Agent Supervisor") == true
                if (isSupervisor) LlmResponse("Unified Executive Answer: workspace files inspected and shell calculation verified = 100.")
                else LlmResponse("Specialist completed work cleanly.")
            }
            val teamEngine = AgentGraphEngine({ synthClient }, { LlmConfig(ModelProviderType.MOCK) }, registry, InMemoryCheckpointStore(), traceStore, workspaceDir = ws)
            val coordinator = MultiAgentCoordinator(
                graphEngine = teamEngine,
                traceStore = traceStore,
                llmConfigProvider = { LlmConfig(ModelProviderType.MOCK) },
                llmClientProvider = { synthClient }
            )
            val teamEvents = coordinator.runTeam(
                parentThreadId = "t-team",
                userPrompt = "Inspect workspace files and run terminal calc",
                policy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED)
            ).toList()

            val completed = teamEvents.filterIsInstance<GraphStreamEvent.RunCompleted>().single()
            assertTrue(
                "Final answer should include supervisor synthesis: ${completed.state.finalAnswer}",
                completed.state.finalAnswer.orEmpty().contains("Unified Executive Answer")
            )
            assertTrue(completed.state.finalAnswer.orEmpty().contains("Specialist Reports"))
            val mergeSpan = teamEvents.filterIsInstance<GraphStreamEvent.SpanRecorded>().last { it.span.name == "multi_agent_merge" }
            assertEquals("true", mergeSpan.span.attributes["synthesized"])
        } finally {
            ws.deleteRecursively()
        }
    }
}
