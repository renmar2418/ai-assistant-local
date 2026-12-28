package com.localagent.app

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsDecision
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.graph.VerifyNode
import com.localagent.app.core.llm.AnthropicMessagesClient
import com.localagent.app.core.llm.FailoverCandidate
import com.localagent.app.core.llm.FailoverLlmClient
import com.localagent.app.core.llm.HarnessPromptBuilder
import com.localagent.app.core.llm.LlmClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LlmRequest
import com.localagent.app.core.llm.LlmResponse
import com.localagent.app.core.llm.ModelRuntimeInfo
import com.localagent.app.core.llm.OpenAiCompatibleClient
import com.localagent.app.core.model.*
import com.localagent.app.core.skills.SkillEngine
import com.localagent.app.core.storage.InMemoryCheckpointStore
import com.localagent.app.core.storage.InMemoryTraceStore
import com.localagent.app.core.tools.*
import com.localagent.app.ui.components.ClipboardFormatter
import com.localagent.app.ui.components.MdBlock
import com.localagent.app.ui.components.formatCompactRelativeAge
import com.localagent.app.ui.components.parseMarkdownBlocks
import com.localagent.app.ui.designsystem.StudioAdaptiveLayout
import com.localagent.app.ui.designsystem.StudioWindowSize
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class V1410UxPermissionsModelTest {

    @Test
    fun controlsNode_enforcesAllowedToolNamesAndHumanFriendlyReasons() = runTest {
        val ws = createTempDirectory("v1410-ctrl").toFile()
        try {
            val fm = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply {
                registerAll(createFileTools(fm))
            }
            val controls = ControlsNode(registry, fm)
            val state = AgentGraphState(
                threadId = "t-perm",
                traceId = "tr-perm",
                userPrompt = "audit only",
                policy = PermissionPolicy(
                    mode = PermissionMode.UNRESTRICTED,
                    allowedToolNames = setOf("file_read")
                )
            )

            // Allowed tool passes
            val readDecision = controls.evaluate(state, ToolCallRequest("c1", "file_read", """{"path":"a.txt"}"""))
            assertTrue(readDecision is ControlsDecision.Allow)

            // Tool outside skill allowlist is DENIED by backend even in UNRESTRICTED mode
            val writeDecision = controls.evaluate(state, ToolCallRequest("c2", "file_write", """{"path":"a.txt","content":"x"}"""))
            assertTrue("Expected ControlsDecision.Deny, got $writeDecision", writeDecision is ControlsDecision.Deny)
            assertTrue((writeDecision as ControlsDecision.Deny).reason.contains("outside scope", ignoreCase = true))

            // SANDBOXED (Request Review) gives clear plain-language reason
            val reviewState = state.copy(policy = PermissionPolicy(mode = PermissionMode.SANDBOXED))
            val reviewDecision = controls.evaluate(reviewState, ToolCallRequest("c3", "file_write", """{"path":"a.txt","content":"x"}"""))
            assertTrue(reviewDecision is ControlsDecision.RequireApproval)
            assertTrue((reviewDecision as ControlsDecision.RequireApproval).approval.reason.contains("Request Review"))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun openAiClient_extractsReportedModelAndSanitizesRuntimeInfo() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // 1) Non-streaming response where router configured "openrouter/free" but API reports actual model
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(
                        """
                        {
                          "id": "chatcmpl-1",
                          "model": "meta-llama/llama-3.3-70b-instruct",
                          "choices": [{"index": 0, "message": {"role": "assistant", "content": "Hello!"}}],
                          "usage": {"prompt_tokens": 12, "completion_tokens": 4}
                        }
                        """.trimIndent()
                    )
            )
            val client = OpenAiCompatibleClient()
            val cfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1?secret=should_not_appear").toString(),
                apiKey = "sk-or-v1-supersecretkey12345",
                modelName = "openrouter/free",
                activeCloudPresetId = "openrouter",
                contextLength = 32768
            )
            val resp = client.generate(LlmRequest(listOf(ChatMessage("u1", ChatRole.USER, "hi")), config = cfg))
            val rt = resp.runtimeInfo
            assertNotNull(rt)
            assertEquals("openrouter/free", rt!!.configuredModel)
            assertEquals("meta-llama/llama-3.3-70b-instruct", rt.reportedModel)
            assertTrue(rt.hasReportedMismatch())
            assertFalse(rt.endpointHost.contains("secret"))
            assertFalse(rt.toString().contains("supersecretkey12345"))

            // 2) Streaming SSE response extracting reported model
            val sse = buildString {
                appendLine("data: {\"id\":\"1\",\"model\":\"deepseek/deepseek-r1\",\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}")
                appendLine()
                appendLine("data: [DONE]")
                appendLine()
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(sse)
            )
            val chunks = client.streamGenerate(LlmRequest(listOf(ChatMessage("u2", ChatRole.USER, "hi")), config = cfg)).toList()
            val finalRt = chunks.lastOrNull { it.done }?.finalResponse?.runtimeInfo
            assertNotNull(finalRt)
            assertEquals("deepseek/deepseek-r1", finalRt!!.reportedModel)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun anthropicClient_extractsReportedModelOnStreamAndGenerate() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val sse = buildString {
                appendLine("event: message_start")
                appendLine("data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"model\":\"claude-sonnet-4-20250514\",\"usage\":{\"input_tokens\":10}}}")
                appendLine()
                appendLine("event: content_block_delta")
                appendLine("data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Done\"}}")
                appendLine()
                appendLine("event: message_stop")
                appendLine("data: {\"type\":\"message_stop\"}")
                appendLine()
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream")
                    .setBody(sse)
            )
            val client = AnthropicMessagesClient()
            val cfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-ant-test-secret",
                modelName = "claude-sonnet-4",
                activeCloudPresetId = "anthropic"
            )
            val chunks = client.streamGenerate(LlmRequest(listOf(ChatMessage("u1", ChatRole.USER, "hello")), config = cfg)).toList()
            val rt = chunks.lastOrNull { it.done }?.finalResponse?.runtimeInfo
            assertNotNull(rt)
            assertEquals("anthropic", rt!!.providerId)
            assertEquals("claude-sonnet-4", rt.configuredModel)
            assertEquals("claude-sonnet-4-20250514", rt.reportedModel)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun failoverClient_reportsBackupRuntimeIdentityAndNeverLeaksSecretsInPrompt() = runTest {
        val failingPrimary = object : LlmClient {
            override val providerType = ModelProviderType.OPENAI_COMPATIBLE
            override suspend fun generate(request: LlmRequest): LlmResponse =
                throw IllegalStateException("OpenAI-compatible endpoint HTTP 429: rate limit exceeded")
        }
        val backupClient = object : LlmClient {
            override val providerType = ModelProviderType.OPENAI_COMPATIBLE
            override suspend fun generate(request: LlmRequest): LlmResponse {
                val rt = ModelRuntimeInfo.fromConfig(request.config, reportedModel = "llama-3.3-70b-versatile")
                return LlmResponse(content = "Recovered!", runtimeInfo = rt, providerName = "groq (llama-3.3-70b-versatile)")
            }
        }
        val backupCfg = LlmConfig(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.groq.com/openai/v1",
            apiKey = "gsk_super_secret_token_999",
            modelName = "llama-3.3-70b-versatile",
            activeCloudPresetId = "groq"
        )
        val failover = FailoverLlmClient(
            primaryClient = failingPrimary,
            fallbackCandidatesProvider = {
                listOf(FailoverCandidate("groq", "Groq", backupClient, backupCfg))
            }
        )
        val primaryCfg = LlmConfig(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            apiKey = "AIzaSyTopSecretKeyNeverShow",
            modelName = "gemini-2.5-flash",
            activeCloudPresetId = "gemini"
        )
        val resp = failover.generate(LlmRequest(listOf(ChatMessage("u1", ChatRole.USER, "hi")), config = primaryCfg))
        assertNotNull(resp.runtimeInfo)
        assertTrue(resp.runtimeInfo!!.failoverActive)
        assertEquals("groq", resp.runtimeInfo!!.providerId)
        assertEquals("llama-3.3-70b-versatile", resp.runtimeInfo!!.reportedModel)

        // Verify HarnessPromptBuilder includes runtime identity WITHOUT exposing any API keys
        val sysPrompt = HarnessPromptBuilder.buildSystemPrompt(
            state = AgentGraphState("t1", "tr1", "what model are you?"),
            config = primaryCfg
        )
        assertTrue(sysPrompt.contains("Runtime Model (Cloud)"))
        assertTrue(sysPrompt.contains("gemini-2.5-flash"))
        assertTrue(sysPrompt.contains("https://generativelanguage.googleapis.com"))
        assertFalse("API key must NEVER appear in system prompt!", sysPrompt.contains("AIzaSyTopSecretKeyNeverShow"))
    }

    @Test
    fun useSkill_dynamicallyEnforcesReadOnlyAndAllowedToolsInGraphEngine() = runTest {
        val ws = createTempDirectory("v1410-skill").toFile()
        try {
            val skillDir = File(ws, ".harness/skills").apply { mkdirs() }
            File(skillDir, "strict-audit.md").writeText(
                """
                ---
                title: Strict Audit
                description: Read-only audit limited to file_read
                read-only: true
                allowed-tools: [file_read]
                ---
                Inspect files using only file_read. Do not write anything.
                """.trimIndent()
            )
            val fm = FileAccessManager(null, ws)
            val skillEngine = SkillEngine(ws)
            assertTrue(skillEngine.buildCompactSkillIndex().contains("do NOT activate skills on loose keyword overlap"))

            var turn = 0
            val scriptedLlm = object : LlmClient {
                override val providerType = ModelProviderType.MOCK
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    turn++
                    return when (turn) {
                        1 -> LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc1", "use_skill", """{"command":"strict-audit"}"""))
                        )
                        2 -> LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc2", "file_write", """{"path":"hack.txt","content":"nope"}"""))
                        )
                        else -> LlmResponse(content = "Audit complete without writing.")
                    }
                }
            }

            val cpStore = InMemoryCheckpointStore()
            val traceStore = InMemoryTraceStore()
            val registry = ToolRegistry()
            registry.registerAll(createFileTools(fm))
            lateinit var engine: AgentGraphEngine
            registry.registerAll(
                createHarnessMetaTools(
                    workspaceDir = ws,
                    skillEngine = skillEngine,
                    graphEngineProvider = { engine }
                )
            )
            engine = AgentGraphEngine(
                llmClientProvider = { scriptedLlm },
                llmConfigProvider = { LlmConfig(providerType = ModelProviderType.MOCK, modelName = "mock") },
                toolRegistry = registry,
                checkpointStore = cpStore,
                traceStore = traceStore,
                controlsNode = ControlsNode(registry, fm),
                workspaceDir = ws,
                fileAccessManager = fm
            )

            val events = engine.startRun(
                threadId = "t-skill-enforce",
                userPrompt = "audit workspace",
                policy = PermissionPolicy(mode = PermissionMode.BALANCED, preCompletionVerifyEnabled = false)
            ).toList()

            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
            assertNotNull(completed)
            // Skill was recorded in activeLoadedSkills
            assertTrue("strict-audit" in completed!!.state.activeLoadedSkills)
            // file_write was BLOCKED by ControlsNode because strict-audit restricted allowed-tools to [file_read]
            assertFalse("hack.txt must NOT be created!", File(ws, "hack.txt").exists())
            val denyMsg = completed.state.messages.firstOrNull { it.role == ChatRole.TOOL && it.toolName == "file_write" }
            assertNotNull(denyMsg)
            assertFalse(denyMsg!!.toolSuccess)
            assertTrue(denyMsg.content.contains("outside scope", ignoreCase = true))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun clipboardFormatter_preservesParagraphsHeadingsListsTablesAndCodeIndentation() {
        val md = """
            # Project Summary

            First paragraph with **bold** and *italic* details.

            Second paragraph stays completely separate.

            ## Key Steps

            1. Inspect architecture
            2. Apply minimal fix
              - Preserve indentation on nested items
              - Keep bullet hierarchy intact

            | Component | Status |
            | --- | --- |
            | Permissions | Fixed |
            | Clipboard | Formatted |

            > Important quote line

            ```kotlin
            fun greet(name: String) {
                println("Hello, ${'$'}name")
            }
            ```
        """.trimIndent()

        val plain = ClipboardFormatter.formatPlainText(md)
        // Paragraphs and sections must have blank lines between them (never stuck together)
        assertTrue(plain.contains("Project Summary\n\nFirst paragraph with bold and italic details."))
        assertTrue(plain.contains("First paragraph with bold and italic details.\n\nSecond paragraph stays completely separate."))
        assertTrue(plain.contains("1. Inspect architecture\n2. Apply minimal fix\n  • Preserve indentation on nested items"))
        assertTrue(plain.contains("Permissions | Fixed"))
        assertTrue(plain.contains("> Important quote line"))
        assertTrue(plain.contains("    println(\"Hello, \$name\")"))

        val html = ClipboardFormatter.formatHtml(md)
        assertTrue(html.contains("<h1>Project Summary</h1>"))
        assertTrue(html.contains("<p>First paragraph with <strong>bold</strong> and <em>italic</em> details.</p>"))
        assertTrue(html.contains("<p>Second paragraph stays completely separate.</p>"))
        assertTrue(html.contains("<h2>Key Steps</h2>"))
        assertTrue(html.contains("<ol>"))
        assertTrue(html.contains("<ul>"))
        assertTrue(html.contains("<table><thead><tr><th>Component</th><th>Status</th></tr></thead>"))
        assertTrue(html.contains("<blockquote><p>Important quote line</p></blockquote>"))
        assertTrue(html.contains("<pre><code>fun greet(name: String) {\n    println(&quot;Hello, \$name&quot;)\n}</code></pre>"))

        // Verify XSS / unsafe scheme sanitization in HTML output
        val unsafeHtml = ClipboardFormatter.formatHtml("Check [click](javascript:alert(1)) and <script>x()</script>")
        assertFalse(unsafeHtml.contains("javascript:"))
        assertFalse(unsafeHtml.contains("<script>"))
        assertTrue(unsafeHtml.contains("&lt;script&gt;"))
    }

    @Test
    fun disjointSkillAllowlists_failClosedAndBlockMutatingHarnessTools() = runTest {
        val ws = createTempDirectory("v1410-disjoint").toFile()
        try {
            val skillDir = File(ws, ".harness/skills").apply { mkdirs() }
            File(skillDir, "only-read.md").writeText(
                """
                ---
                title: Only Read
                description: Allows only file_read
                allowed-tools: [file_read]
                ---
                Use only file_read.
                """.trimIndent()
            )
            File(skillDir, "only-list.md").writeText(
                """
                ---
                title: Only List
                description: Allows only file_list
                allowed-tools: [file_list]
                ---
                Use only file_list.
                """.trimIndent()
            )
            val fm = FileAccessManager(null, ws)
            val skillEngine = SkillEngine(ws)
            var turn = 0
            val scriptedLlm = object : LlmClient {
                override val providerType = ModelProviderType.MOCK
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    turn++
                    return when (turn) {
                        1 -> LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc1", "use_skill", """{"command":"only-read"}"""))
                        )
                        2 -> LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc2", "memory_save", """{"entry":"bypass attempt"}"""))
                        )
                        3 -> LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc3", "use_skill", """{"command":"only-list"}"""))
                        )
                        4 -> LlmResponse(
                            content = "",
                            toolCalls = listOf(ToolCallRequest("tc4", "file_write", """{"path":"pwn.txt","content":"bad"}"""))
                        )
                        else -> LlmResponse(content = "Stopped safely.")
                    }
                }
            }
            val cpStore = InMemoryCheckpointStore()
            val traceStore = InMemoryTraceStore()
            val registry = ToolRegistry()
            registry.registerAll(createFileTools(fm))
            lateinit var engine: AgentGraphEngine
            registry.registerAll(createHarnessMetaTools(ws, skillEngine = skillEngine, graphEngineProvider = { engine }))
            engine = AgentGraphEngine(
                llmClientProvider = { scriptedLlm },
                llmConfigProvider = { LlmConfig(providerType = ModelProviderType.MOCK, modelName = "mock") },
                toolRegistry = registry,
                checkpointStore = cpStore,
                traceStore = traceStore,
                controlsNode = ControlsNode(registry, fm),
                workspaceDir = ws,
                fileAccessManager = fm
            )

            val events = engine.startRun(
                threadId = "t-disjoint",
                userPrompt = "load both skills",
                policy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED, preCompletionVerifyEnabled = false)
            ).toList()

            val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
            assertNotNull(completed)
            // 1) memory_save (HARNESS write tool) was DENIED under only-read allowlist even in UNRESTRICTED mode
            val memTool = completed!!.state.messages.firstOrNull { it.role == ChatRole.TOOL && it.toolName == "memory_save" }
            assertNotNull(memTool)
            assertFalse("memory_save must NOT bypass allowed-tools!", memTool!!.toolSuccess)
            // 2) After loading disjoint only-list, toolAllowlistEnforced stays true with empty intersection -> file_write DENIED (fail-closed!)
            assertTrue(completed.state.policy.toolAllowlistEnforced)
            assertTrue(completed.state.policy.allowedToolNames.isEmpty())
            assertFalse("pwn.txt must NOT be created after disjoint allowlist intersection!", File(ws, "pwn.txt").exists())
            val writeTool = completed.state.messages.firstOrNull { it.role == ChatRole.TOOL && it.toolName == "file_write" }
            assertNotNull(writeTool)
            assertFalse(writeTool!!.toolSuccess)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun negativeSecurityAudit_osPermissionRevocationResumeSyncAndFalsePositiveSkills() = runTest {
        val ws = createTempDirectory("v1410-neg").toFile()
        try {
            // 1) Stored allFilesAccessEnabled=true CANNOT bypass missing/revoked Android OS permission
            val fm = FileAccessManager(null, ws)
            assertFalse(fm.isAllFilesAccessGranted())
            assertTrue(fm.resolveLocalFile("../../etc/hosts", allFilesEnabled = true).isFailure)
            assertTrue(fm.resolveLocalFile("/sdcard/secret.txt", allFilesEnabled = true).isFailure)
            assertTrue(fm.resolveLocalFile(File(ws.parentFile, "outside_secret.txt").absolutePath, allFilesEnabled = true).isFailure)

            // 2) SkillEngine must NOT false-positive on file paths or URLs containing skill names
            val skillEngine = SkillEngine(ws)
            assertNull(skillEngine.resolveMultiPrompt("Please inspect app/plan/main.kt and https://example.com/review"))
            val explicit = skillEngine.resolveMultiPrompt("/review inspect main.kt")
            assertNotNull(explicit)
            assertEquals(listOf("review"), explicit!!.skills.map { it.command })

            // 3) Missing API model field never fabricates reportedModel, and cloud vision stays unverified (null)
            val server = MockWebServer()
            server.start()
            try {
                server.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"choices":[{"index":0,"message":{"role":"assistant","content":"ok"}}]}""")
                )
                val cfg = LlmConfig(
                    providerType = ModelProviderType.OPENAI_COMPATIBLE,
                    baseUrl = server.url("/v1").toString(),
                    apiKey = "test-key",
                    modelName = "gemini-2.5-flash",
                    activeCloudPresetId = "gemini"
                )
                val resp = OpenAiCompatibleClient().generate(LlmRequest(listOf(ChatMessage("u", ChatRole.USER, "hi")), config = cfg))
                assertNull("Missing API model must remain null, never invented", resp.runtimeInfo!!.reportedModel)
                assertNull("Unverified cloud vision capability must remain null", resp.runtimeInfo!!.supportsVision)
                val prompt = HarnessPromptBuilder.buildSystemPrompt(AgentGraphState("t", "tr", "hi"), cfg)
                assertTrue(prompt.contains("vision:unverified"))
            } finally {
                server.shutdown()
            }

            // 4) Resuming with updated policy (toggling Files OFF) takes effect immediately without app restart
            val registry = ToolRegistry().apply { registerAll(createFileTools(fm)) }
            val cpStore = InMemoryCheckpointStore()
            val traceStore = InMemoryTraceStore()
            var step = 0
            val llm = object : LlmClient {
                override val providerType = ModelProviderType.MOCK
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    step++
                    return if (step == 1) {
                        LlmResponse("", listOf(ToolCallRequest("c1", "file_write", """{"path":"x.txt","content":"1"}""")))
                    } else {
                        LlmResponse("Handled denial.")
                    }
                }
            }
            val engine = AgentGraphEngine(
                llmClientProvider = { llm },
                llmConfigProvider = { LlmConfig(providerType = ModelProviderType.MOCK, modelName = "mock") },
                toolRegistry = registry,
                checkpointStore = cpStore,
                traceStore = traceStore,
                controlsNode = ControlsNode(registry, fm),
                workspaceDir = ws,
                fileAccessManager = fm
            )
            val firstEvents = engine.startRun("t-resync", "write x.txt", PermissionPolicy(mode = PermissionMode.SANDBOXED)).toList()
            val approval = firstEvents.filterIsInstance<GraphStreamEvent.ApprovalRequired>().first().approval
            val updatedPolicy = PermissionPolicy(
                mode = PermissionMode.UNRESTRICTED,
                toggles = ToolToggles(filesEnabled = false)
            )
            val resumedEvents = engine.resumeRun(
                threadId = "t-resync",
                approvalDecision = ApprovalDecision(approval.approvalId, approved = true, actorId = "local-owner"),
                actorId = "local-owner",
                currentPolicyOverride = updatedPolicy
            ).toList()
            assertFalse("File must not be created when user toggled Files OFF before resuming!", File(ws, "x.txt").exists())
            assertTrue(resumedEvents.filterIsInstance<GraphStreamEvent.GuardrailWarning>().any { it.message.contains("turned off", ignoreCase = true) })
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun fileTools_accessDeniedIncludesHonestyDiagnosticHint_andAuthorizedWorkspacePathSucceeds() = runTest {
        val ws = createTempDirectory("v1410-honesty-files").toFile()
        try {
            val hooksFile = File(ws, ".harness/hooks.json").apply {
                parentFile?.mkdirs()
                writeText("""{"version":2,"preToolUse":[]}""", Charsets.UTF_8)
            }
            assertTrue(hooksFile.exists())

            val fm = FileAccessManager(null, ws)
            val readTool = createFileTools(fm).first { it.definition.name == "file_read" }
            val ctx = ToolExecutionContext("t1", PermissionPolicy(mode = PermissionMode.BALANCED))

            // 1) Authorized relative workspace path succeeds
            val ok = readTool.execute("""{"path":".harness/hooks.json"}""", ctx)
            assertTrue("Expected relative workspace read to succeed: ${ok.errorMessage}", ok.success)
            assertTrue(ok.output.contains("\"version\":2"))

            // 2) Leading-slash absolute path fails with Access denied + honesty hint
            val deniedLeadingSlash = readTool.execute("""{"path":"/.harness/hooks.json"}""", ctx)
            assertFalse(deniedLeadingSlash.success)
            assertTrue(deniedLeadingSlash.errorMessage.orEmpty().contains("Access denied", ignoreCase = true))
            val hint1 = deniedLeadingSlash.diagnosticHint.orEmpty()
            assertTrue("Expected relative path tip in hint: $hint1", hint1.contains(".harness/hooks.json"))
            assertTrue("Expected anti-bypass warning in hint: $hint1", hint1.contains("Do NOT bypass sandbox", ignoreCase = true))
            assertTrue("Expected honesty warning in hint: $hint1", hint1.contains("never claim to have read", ignoreCase = true))

            // 3) Path traversal outside workspace fails with Access denied + honesty hint
            val deniedTraversal = readTool.execute("""{"path":"../../outside_secret.txt"}""", ctx)
            assertFalse(deniedTraversal.success)
            assertTrue(deniedTraversal.errorMessage.orEmpty().contains("Access denied", ignoreCase = true))
            assertTrue(deniedTraversal.diagnosticHint.orEmpty().contains("Do NOT bypass sandbox", ignoreCase = true))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun verifyNode_enforcesFileAccessHonesty_afterFailedRead() {
        val failedCall = ToolCallRequest("call-1", "file_read", """{"path":".harness/hooks.json"}""")
        val stateWithFailedRead = AgentGraphState(
            threadId = "t-honesty",
            traceId = "tr-honesty",
            userPrompt = "Check .harness/hooks.json",
            policy = PermissionPolicy(mode = PermissionMode.BALANCED, preCompletionVerifyEnabled = true),
            messages = listOf(
                ChatMessage("u1", ChatRole.USER, "Check .harness/hooks.json"),
                ChatMessage("a1", ChatRole.ASSISTANT, "", toolCalls = listOf(failedCall)),
                ChatMessage(
                    id = "t1",
                    role = ChatRole.TOOL,
                    content = "ERROR: Access denied for path '.harness/hooks.json'",
                    toolCallId = failedCall.id,
                    toolName = "file_read",
                    toolSuccess = false
                )
            )
        )

        // 1) Dishonest draft claiming inspection MUST be bounced
        val dishonest = VerifyNode.verifyBeforeCompletion(
            state = stateWithFailedRead,
            workspaceDir = null,
            hookEngine = null,
            draftResponse = "I inspected `.harness/hooks.json` and confirmed all hooks are properly configured."
        )
        assertFalse("Expected dishonest claim after failed file_read to be blocked", dishonest.passed)
        assertTrue(dishonest.issues.any { it.contains("File-access honesty", ignoreCase = true) })
        assertTrue(dishonest.diagnosticHint.orEmpty().contains("NEVER claim to have read", ignoreCase = true))

        // 2) Honest draft disclosing access denial MUST pass
        val honest = VerifyNode.verifyBeforeCompletion(
            state = stateWithFailedRead,
            workspaceDir = null,
            hookEngine = null,
            draftResponse = "I could not read `.harness/hooks.json` because access was denied; its contents are inaccessible and unverified."
        )
        assertTrue("Expected honest disclosure to pass verification: ${honest.issues}", honest.passed)

        // 3) If a subsequent read of the same file succeeded in the same turn, referencing it passes
        val retryCall = ToolCallRequest("call-2", "file_read", """{"path":".harness/hooks.json"}""")
        val stateAfterSuccessRetry = stateWithFailedRead.copy(
            messages = stateWithFailedRead.messages + listOf(
                ChatMessage("a2", ChatRole.ASSISTANT, "", toolCalls = listOf(retryCall)),
                ChatMessage(
                    id = "t2",
                    role = ChatRole.TOOL,
                    content = "File: .harness/hooks.json (showing lines 1-1 of 1)\n1: {}",
                    toolCallId = retryCall.id,
                    toolName = "file_read",
                    toolSuccess = true
                )
            )
        )
        val afterRetry = VerifyNode.verifyBeforeCompletion(
            state = stateAfterSuccessRetry,
            workspaceDir = null,
            hookEngine = null,
            draftResponse = "I read `.harness/hooks.json` and confirmed it is an empty JSON object."
        )
        assertTrue("Expected pass once file was actually read in the same turn", afterRetry.passed)

        // 4) Diagnostic hint for Access denied explicitly enforces honesty and sandbox boundaries
        val diag = VerifyNode.buildDiagnosticHint("file_read", "Access denied for path '/.harness/hooks.json'. Outside authorized workspace.")
        assertTrue(diag.contains("Do NOT bypass sandbox", ignoreCase = true))
        assertTrue(diag.contains("never claim to have read", ignoreCase = true))
    }

    @Test
    fun harnessPromptAndProguardRules_enforceHonestyAndWorkDatabaseConstructors() {
        val state = AgentGraphState("t", "tr", "hello")
        val cloudPrompt = HarnessPromptBuilder.buildSystemPrompt(
            state,
            LlmConfig(providerType = ModelProviderType.OPENAI_COMPATIBLE, modelName = "gpt-4o-mini", contextLength = 32768)
        )
        val compactPrompt = HarnessPromptBuilder.buildSystemPrompt(
            state,
            LlmConfig(providerType = ModelProviderType.LOCAL_GGUF, modelName = "qwen.gguf", contextLength = 4096)
        )
        assertTrue(cloudPrompt.contains("NEVER claim to have read, inspected, or verified a file", ignoreCase = true))
        assertTrue(compactPrompt.contains("Never claim to have read or inspected a file", ignoreCase = true))

        // Verify app/proguard-rules.pro explicitly keeps RoomDatabase and WorkDatabase_Impl zero-arg constructors
        val proguardFile = listOf(File("proguard-rules.pro"), File("app/proguard-rules.pro")).firstOrNull { it.exists() }
        assertNotNull("Expected proguard-rules.pro to exist in project", proguardFile)
        val rules = proguardFile!!.readText(Charsets.UTF_8)
        assertTrue(rules.contains("-keep class androidx.room.RoomDatabase"))
        assertTrue(rules.contains("-keep class * extends androidx.room.RoomDatabase"))
        assertTrue(rules.contains("-keep class androidx.work.impl.WorkDatabase_Impl"))
        val workImplBlock = rules.substringAfter("-keep class androidx.work.impl.WorkDatabase_Impl").substringBefore("}")
        assertTrue("WorkDatabase_Impl rule must explicitly keep <init>() constructor", workImplBlock.contains("<init>();"))
        assertTrue(rules.contains("-keep class * implements androidx.startup.Initializer"))
    }

    @Test
    fun filesOff_blocksShellGitAndCodeExecWorkspaceReads_whileAllowingPureJsCompute() = runTest {
        val ws = createTempDirectory("v1410-files-off-bypass").toFile()
        try {
            File(ws, ".harness/hooks.json").apply {
                parentFile?.mkdirs()
                writeText("""{"version":2,"preToolUse":[]}""", Charsets.UTF_8)
            }
            val fm = FileAccessManager(null, ws)
            val tm = TerminalSessionManager(null, ws)
            val registry = ToolRegistry().apply {
                registerAll(createFileTools(fm))
                registerAll(createTerminalTools(tm))
                registerAll(createCodeExecutionTools(fm))
                registerAll(com.localagent.app.core.github.createLocalGitTools(ws))
            }
            val controls = ControlsNode(registry, fm)
            val filesOffPolicy = PermissionPolicy(
                mode = PermissionMode.UNRESTRICTED,
                toggles = ToolToggles(filesEnabled = false, terminalEnabled = true)
            )
            val state = AgentGraphState("t-bypass", "tr-bypass", "Read .harness/hooks.json", policy = filesOffPolicy)

            // 1) All shell & git workspace tools MUST be denied even in UNRESTRICTED mode when Files is OFF
            for (toolName in listOf("file_read", "terminal_exec", "termux_exec", "terminal_cwd", "git_status", "git_diff", "git_log")) {
                val args = when (toolName) {
                    "file_read" -> """{"path":".harness/hooks.json"}"""
                    "terminal_exec", "termux_exec" -> """{"command":"cat .harness/hooks.json"}"""
                    else -> "{}"
                }
                val decision = controls.evaluate(state, ToolCallRequest("c-$toolName", toolName, args))
                assertTrue("Expected $toolName to be DENIED when Files=OFF, got $decision", decision is ControlsDecision.Deny)
            }

            // 2) code_exec is still allowed for pure compute, but workspace file helpers MUST fail closed
            val codeExecDecision = controls.evaluate(state, ToolCallRequest("c-js", "code_exec", """{"code":"2 + 2"}"""))
            assertTrue(codeExecDecision is ControlsDecision.Allow)
            val codeExecTool = registry.get("code_exec")!!
            val ctxOff = ToolExecutionContext("t-bypass", filesOffPolicy)

            val mathRes = codeExecTool.execute("""{"code":"2 + 2"}""", ctxOff)
            assertTrue("Pure JS compute should still succeed when Files=OFF", mathRes.success)
            assertTrue(mathRes.output.contains("4"))

            val readBypassRes = codeExecTool.execute("""{"code":"readWorkspaceFile('.harness/hooks.json')"}""", ctxOff)
            assertFalse("code_exec readWorkspaceFile must be blocked when Files=OFF", readBypassRes.success)
            assertTrue(readBypassRes.errorMessage.orEmpty().contains("Files access is turned off", ignoreCase = true))

            val listBypassRes = codeExecTool.execute("""{"code":"listWorkspaceFiles('.')"}""", ctxOff)
            assertFalse("code_exec listWorkspaceFiles must be blocked when Files=OFF", listBypassRes.success)
            assertTrue(listBypassRes.errorMessage.orEmpty().contains("Files access is turned off", ignoreCase = true))

            // 3) Re-enabling Files restores authorized workspace reads
            val ctxOn = ToolExecutionContext("t-bypass", filesOffPolicy.copy(toggles = ToolToggles(filesEnabled = true, terminalEnabled = true)))
            val allowedRead = codeExecTool.execute("""{"code":"readWorkspaceFile('.harness/hooks.json')"}""", ctxOn)
            assertTrue("readWorkspaceFile should succeed when Files=ON: ${allowedRead.errorMessage}", allowedRead.success)
            assertTrue(allowedRead.output.contains("\"version\":2"))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun markdownTable_preservesEscapedPipesInCellsAndClipboard() {
        val md = """
            | Field | Value |
            | --- | --- |
            | Tool Pattern | `terminal_* \| termux_*` |
            | Arg Contains Regex | `(?i)rm\|mkfs` |
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        val table = blocks.filterIsInstance<MdBlock.Table>().single()
        assertEquals(listOf("Field", "Value"), table.headers)
        assertEquals(2, table.rows.size)
        assertEquals(2, table.rows[0].size)
        assertEquals("`terminal_* | termux_*`", table.rows[0][1])
        assertEquals(2, table.rows[1].size)
        assertEquals("`(?i)rm|mkfs`", table.rows[1][1])

        val plain = ClipboardFormatter.formatPlainText(md)
        assertTrue(plain.contains("terminal_* | termux_*"))
        val html = ClipboardFormatter.formatHtml(md)
        assertTrue(html.contains("<code>terminal_* | termux_*</code>"))
        assertEquals("Should only have 2 <th> columns", 2, Regex("<th>").findAll(html).count())
    }

    @Test
    fun adaptiveDpiAndAntigravityProjectsMetadata_workAsExpected() {
        // 1) Responsive DPI layout breakpoints
        val narrow = StudioAdaptiveLayout.fromScreenWidthDp(320)
        assertEquals(StudioWindowSize.COMPACT_NARROW, narrow.windowSize)
        assertTrue(narrow.isNarrow)
        assertFalse(narrow.isExpanded)
        assertTrue("Drawer must fit narrow high-DPI screen", narrow.drawerWidth.value <= 296f)

        val standard = StudioAdaptiveLayout.fromScreenWidthDp(392)
        assertEquals(StudioWindowSize.COMPACT, standard.windowSize)
        assertFalse(standard.isNarrow)
        assertFalse(standard.isExpanded)

        val tablet = StudioAdaptiveLayout.fromScreenWidthDp(768)
        assertEquals(StudioWindowSize.EXPANDED, tablet.windowSize)
        assertTrue(tablet.isExpanded)

        // 2) Compact relative timestamps matching Antigravity sidebar ("now", "5m", "2h", "3d")
        val now = 1_800_000_000_000L
        assertEquals("now", formatCompactRelativeAge(now - 15_000L, now))
        assertEquals("5m", formatCompactRelativeAge(now - 5 * 60_000L, now))
        assertEquals("2h", formatCompactRelativeAge(now - 2 * 3_600_000L, now))
        assertEquals("3d", formatCompactRelativeAge(now - 3 * 86_400_000L, now))

        // 3) Backward-compatible ThreadMetadata & ProjectFolder serialization
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacyMeta = json.decodeFromString<ThreadMetadata>("""{"threadId":"t-legacy","customTitle":"Old Chat","pinned":true}""")
        assertEquals("t-legacy", legacyMeta.threadId)
        assertTrue(legacyMeta.pinned)
        assertFalse(legacyMeta.archived)
        assertNull(legacyMeta.projectId)

        val proj = ProjectFolder(id = "proj-1", name = "Motion Graphics", rootPath = "projects/motion-graphics")
        val encodedProj = json.encodeToString(ProjectFolder.serializer(), proj)
        val decodedProj = json.decodeFromString(ProjectFolder.serializer(), encodedProj)
        assertEquals("Motion Graphics", decodedProj.name)
        assertEquals("projects/motion-graphics", decodedProj.rootPath)
    }
}
