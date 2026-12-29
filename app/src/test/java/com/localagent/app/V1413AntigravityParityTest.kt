package com.localagent.app

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsDecision
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.graph.SnapshotRewindManager
import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.core.guardrails.WorkspaceTrustManager
import com.localagent.app.core.llm.AnthropicMessagesClient
import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.ContextPinResolver
import com.localagent.app.core.llm.ContextPinType
import com.localagent.app.core.llm.LlamaCppClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LlmRequest
import com.localagent.app.core.llm.MockLlmClient
import com.localagent.app.core.llm.OpenAiCompatibleClient
import com.localagent.app.core.llm.ThinkingEffort
import com.localagent.app.core.model.*
import com.localagent.app.core.multiagent.DynamicWorkflowEngine
import com.localagent.app.core.multiagent.WorkflowBudget
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.remote.WorkstationBridgeManager
import com.localagent.app.core.skills.SkillEngine
import com.localagent.app.core.storage.CheckpointStore
import com.localagent.app.core.storage.RagStore
import com.localagent.app.core.storage.TraceStore
import com.localagent.app.core.theme.CustomThemeManager
import com.localagent.app.core.theme.CustomThemePreset
import com.localagent.app.core.tools.*
import com.localagent.app.ui.components.MdBlock
import com.localagent.app.ui.components.parseGitDiffLineMarkers
import com.localagent.app.ui.components.parseMarkdownBlocks
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class V1413AntigravityParityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryCheckpointStore : CheckpointStore {
        private val records = LinkedHashMap<String, MutableList<CheckpointRecord>>()
        override fun saveCheckpoint(record: CheckpointRecord) {
            records.getOrPut(record.threadId) { mutableListOf() }.add(record)
        }
        override fun getLatestCheckpoint(threadId: String): CheckpointRecord? = records[threadId]?.lastOrNull()
        override fun getCheckpoints(threadId: String): List<CheckpointRecord> = records[threadId].orEmpty()
        override fun listThreads(): List<CheckpointRecord> = records.values.mapNotNull { it.lastOrNull() }
        override fun deleteThread(threadId: String) { records.remove(threadId) }
    }

    private class NoOpTraceStore : TraceStore {
        override fun recordSpan(span: TraceSpan) {}
        override fun listSpans(threadId: String?, limit: Int): List<TraceSpan> = emptyList()
        override fun clear() {}
    }

    private class NoOpRagStore : RagStore {
        override fun upsertDocument(doc: RagDocumentRecord, chunks: List<RagChunkRecord>) {}
        override fun listDocuments(): List<RagDocumentRecord> = emptyList()
        override fun deleteDocument(docId: String) {}
        override fun getAllChunks(): List<RagChunkRecord> = emptyList()
        override fun searchKeyword(query: String, limit: Int): List<Pair<RagChunkRecord, Double>> = emptyList()
    }

    @Test
    fun thinkingEffort_openAiDowngradesXhighToHighAndOmitsOnHttp400() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            // 1st call sends xhigh -> rejected; 2nd downgrades to high -> rejected; 3rd omits -> succeeds!
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Unsupported reasoning_effort: xhigh"}}"""))
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Unknown parameter reasoning_effort"}}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"id":"c1","model":"test-model","choices":[{"message":{"role":"assistant","content":"Done cleanly"}}]}"""
                )
            )

            val client = OpenAiCompatibleClient()
            val cfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                modelName = "test-model",
                thinkingEffort = ThinkingEffort.EXTRA
            )
            val resp = client.generate(
                LlmRequest(
                    messages = listOf(ChatMessage("u1", ChatRole.USER, "Hello")),
                    config = cfg
                )
            )
            assertEquals("Done cleanly", resp.content)
            assertEquals(3, server.requestCount)

            val req1 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val req2 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val req3 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals("xhigh", req1["reasoning_effort"]?.jsonPrimitive?.content)
            assertEquals("high", req2["reasoning_effort"]?.jsonPrimitive?.content)
            assertFalse(req3.containsKey("reasoning_effort"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun thinkingEffort_anthropicSerializesBudgetAndFallsBackOnHttp400() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"thinking is not supported on this model"}}"""))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"id":"m1","model":"claude-3-5-haiku-latest","content":[{"type":"text","text":"Fallback ok"}]}"""
                )
            )
            val client = AnthropicMessagesClient()
            val cfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-ant-test",
                modelName = "claude-3-5-haiku-latest",
                maxTokens = 2048,
                thinkingEffort = ThinkingEffort.HIGH
            )
            val resp = client.generate(
                LlmRequest(messages = listOf(ChatMessage("u1", ChatRole.USER, "Hi")), config = cfg)
            )
            assertEquals("Fallback ok", resp.content)
            val req1 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val req2 = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertTrue(req1.containsKey("thinking"))
            assertEquals("10000", req1["thinking"]!!.jsonObject["budget_tokens"]!!.jsonPrimitive.content)
            assertFalse(req2.containsKey("thinking"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun thinkingEffort_llamaCppInjectsDirectives() {
        val lowPrompt = LlamaCppClient.formatChatPrompt(
            messages = listOf(ChatMessage("u1", ChatRole.USER, "2+2?")),
            tools = emptyList(),
            modelName = "qwen3-4b",
            thinkingEffort = ThinkingEffort.LOW
        )
        val highPrompt = LlamaCppClient.formatChatPrompt(
            messages = listOf(ChatMessage("u1", ChatRole.USER, "Solve puzzle")),
            tools = emptyList(),
            modelName = "qwen3-4b",
            thinkingEffort = ThinkingEffort.EXTRA
        )
        assertTrue(lowPrompt.contains("/no_think"))
        assertTrue(highPrompt.contains("/think"))
    }

    @Test
    fun conversationFork_protectsPreForkFileSnapshotsFromRollback() {
        val ws = tempFolder.newFolder("ws_fork")
        val targetFile = File(ws, "app.txt").apply { writeText("v2_after_edit") }
        val cpStore = InMemoryCheckpointStore()
        val registry = ToolRegistry()
        val engine = AgentGraphEngine(
            llmClientProvider = { MockLlmClient() },
            llmConfigProvider = { LlmConfig(ModelProviderType.MOCK) },
            toolRegistry = registry,
            checkpointStore = cpStore,
            traceStore = NoOpTraceStore(),
            controlsNode = ControlsNode(registry),
            ragEngine = HybridRagEngine(NoOpRagStore()),
            workspaceDir = ws
        )

        val u1 = ChatMessage("u1", ChatRole.USER, "Edit app.txt")
        val a1 = ChatMessage("a1", ChatRole.ASSISTANT, "Edited app.txt to v2.")
        val preForkSnap = FileRollbackSnapshot(
            id = "snap-1",
            path = "app.txt",
            existedBefore = true,
            previousContent = "v1_original",
            turnUserMessageId = "u1"
        )
        engine.saveExternalState(
            AgentGraphState(
                threadId = "parent-thread",
                traceId = "tr-1",
                userPrompt = "Edit app.txt",
                messages = listOf(u1, a1),
                fileSnapshots = listOf(preForkSnap),
                status = GraphRunStatus.COMPLETED
            )
        )

        val forked = engine.forkThread("parent-thread", upToMessageId = "a1", newThreadId = "fork-thread")
        assertNotNull(forked)
        assertEquals("parent-thread", forked!!.forkedFromThreadId)
        assertEquals("a1", forked.forkPointMessageId)
        assertTrue(forked.fileSnapshots.all { it.preForkReadOnly })

        // Rewinding with restoreFiles=true inside the fork MUST NOT revert pre-fork edits!
        val rewind = engine.rewindToMessage("fork-thread", "u1", restoreFiles = true)
        assertNotNull(rewind)
        assertEquals("v2_after_edit", targetFile.readText())
        assertTrue(rewind!!.warnings.any { it.contains("Protected", ignoreCase = true) })

        // Direct SnapshotRewindManager check
        val snapMgr = SnapshotRewindManager(workspaceDir = ws)
        assertTrue(snapMgr.restoreSnapshot(preForkSnap.copy(preForkReadOnly = true), false).isFailure)
    }

    @Test
    fun workspaceTrust_restrictsExternalSafAndAutoApprovesVerifiedReadOnlyMcp() = runTest {
        val ws = tempFolder.newFolder("ws_trust")
        val trustMgr = WorkspaceTrustManager(ws)

        val internalProj = ProjectFolder(id = "p-int", name = "My App", rootPath = File(ws, "projects/my-app").absolutePath, isSaf = false)
        val externalSafProj = ProjectFolder(id = "p-saf", name = "External Repo", rootPath = "saf://tree/repo", isSaf = true)

        assertTrue(trustMgr.isProjectTrusted(internalProj))
        assertFalse(trustMgr.isProjectTrusted(externalSafProj))

        trustMgr.markPluginNeedsReview("custom-plugin")
        assertTrue(trustMgr.isPluginPendingReview("custom-plugin"))
        trustMgr.approvePluginAfterReview("custom-plugin")
        assertFalse(trustMgr.isPluginPendingReview("custom-plugin"))

        val registry = ToolRegistry()
        val readOnlyMcpTool = object : AgentTool {
            override val definition = ToolDefinition(
                name = "mcp_ext_docs_search",
                description = "Search docs",
                category = ToolCategory.MCP,
                riskLevel = ToolRiskLevel.NETWORK_WRITE, // Even if conservatively typed, verified readOnlyHint auto-approves in Balanced!
                readOnlyVerified = true
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext) = ToolResult(true, "ok")
        }
        registry.register(readOnlyMcpTool)

        // When untrusted (Restricted Mode), external MCP is blocked!
        val restrictedControls = ControlsNode(registry, workspaceTrustedProvider = { false })
        val state = AgentGraphState(
            threadId = "t1",
            traceId = "tr1",
            userPrompt = "search docs",
            policy = PermissionPolicy(mode = PermissionMode.BALANCED)
        )
        val denied = restrictedControls.evaluate(state, ToolCallRequest("c1", "mcp_ext_docs_search", "{}"))
        assertTrue(denied is ControlsDecision.Deny)

        // After trusting, verified readOnly MCP auto-approves in Balanced mode!
        trustMgr.trustProject(externalSafProj.id)
        assertTrue(trustMgr.isProjectTrusted(externalSafProj))
        val trustedControls = ControlsNode(registry, workspaceTrustedProvider = { trustMgr.isProjectTrusted(externalSafProj) })
        val allowed = trustedControls.evaluate(state, ToolCallRequest("c1", "mcp_ext_docs_search", "{}"))
        assertTrue(allowed is ControlsDecision.Allow)
    }

    @Test
    fun guardrails_blocksPasswordVaultDomainsAndDetectsTrackingPixels() {
        assertEquals(16, GuardrailsEngine.PASSWORD_VAULT_DOMAINS.size)
        assertTrue(GuardrailsEngine.checkEgressAllowed("https://my.1password.com/vaults").isFailure)
        assertTrue(GuardrailsEngine.checkEgressAllowed("https://vault.bitwarden.com/#/login").isFailure)
        assertTrue(GuardrailsEngine.checkEgressAllowed("https://passwords.google.com/").isFailure)
        assertTrue(GuardrailsEngine.checkEgressAllowed("https://pass.proton.me/").isFailure)
        assertTrue(GuardrailsEngine.checkEgressAllowed("https://example.com/docs").isSuccess)

        assertTrue(GuardrailsEngine.isLikelyTrackingPixelUrl("https://tracker.example.com/open.gif?w=1&h=1"))
        assertEquals("cdn.example.com", GuardrailsEngine.extractExternalImageHost("https://cdn.example.com/pic.png"))
        assertNull(GuardrailsEngine.extractExternalImageHost("/local/workspace/diagram.png"))
    }

    @Test
    fun customThemes_saveLoadAndDeleteRoundTrip() {
        val ws = tempFolder.newFolder("ws_themes")
        val mgr = CustomThemeManager(ws)
        assertTrue(mgr.listThemes().size >= 5)

        val saved = mgr.saveCustomTheme(
            CustomThemePreset(
                id = "ocean_dusk",
                name = "Ocean Dusk",
                darkPrimaryHex = "#38bdf8",
                lightPrimaryHex = "#0284c7",
                wallpaperGradientStartHex = "#0f172a",
                wallpaperGradientEndHex = "#020617"
            )
        ).getOrThrow()
        assertEquals("#38BDF8", saved.darkPrimaryHex)
        assertEquals("Ocean Dusk", mgr.findById("ocean_dusk").name)
        assertTrue(File(ws, ".harness/themes/ocean_dusk.json").exists())
        assertTrue(mgr.deleteCustomTheme("ocean_dusk"))
        assertFalse(mgr.deleteCustomTheme("studio_default"))
    }

    @Test
    fun markdownParser_parsesAgentEmbedAutomationCardsAndClickToLoadImages() {
        val md = """
            ![Tracking](https://mail.example.com/1x1/pixel.gif)
            ![Chart](https://cdn.example.com/chart.png)
            <agent-embed title="Live Calculator">
            <div>42</div>
            </agent-embed>
            [automation-card id="WORKSPACE_DIGEST" title="Daily Digest" schedule="Every 24h" model="gemini-2.5-flash" enabled="true"]
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        val images = blocks.filterIsInstance<MdBlock.ImageBlock>()
        assertEquals(1, images.size) // Tracking pixel skipped!
        assertEquals("cdn.example.com", images.first().externalHost)

        val embeds = blocks.filterIsInstance<MdBlock.AgentEmbed>()
        assertEquals(1, embeds.size)
        assertEquals("Live Calculator", embeds.first().title)
        assertTrue(embeds.first().html.contains("<div>42</div>"))

        val cards = blocks.filterIsInstance<MdBlock.AutomationCard>()
        assertEquals(1, cards.size)
        assertEquals("WORKSPACE_DIGEST", cards.first().routineId)
        assertTrue(cards.first().enabled)
    }

    @Test
    fun browserPickerAndGitGutterMarkers_parseCorrectly() {
        val ctrl = BrowserController()
        val parsed = ctrl.parsePickedElementPayload(
            """{"tag":"button","selector":"#submit-btn","text":"Checkout","ariaLabel":"Submit order","htmlSnippet":"<button id=\"submit-btn\">Checkout</button>","pageUrl":"https://shop.example.com"}"""
        )
        assertNotNull(parsed)
        assertEquals("#submit-btn", parsed!!.selector)
        val ctx = ctrl.formatPickedElementContext(parsed)
        assertTrue(ctx.contains("<button>"))
        assertTrue(ctx.contains("Checkout"))

        val markers = parseGitDiffLineMarkers(
            """
            @@ -10,0 +11,2 @@
            +added1
            +added2
            @@ -20,1 +22,1 @@
            -old
            +mod
            @@ -30,2 +31,0 @@
            -del1
            -del2
            """.trimIndent()
        )
        assertEquals('+', markers[11])
        assertEquals('+', markers[12])
        assertEquals('~', markers[22])
        assertEquals('-', markers[31])
    }

    @Test
    fun workstationBridge_importsPairingUriAndBuildsConfigs() {
        val ws = tempFolder.newFolder("ws_remote")
        val mgr = WorkstationBridgeManager(ws)
        val uri = "antigravity-local://pair?name=DevBox&baseUrl=http%3A%2F%2F192.168.1.42%3A45160&mcpUrl=http%3A%2F%2F192.168.1.42%3A45160%2Fmcp&model=qwen3%3A14b&token=secret123"
        val res = mgr.parseAndImportPairing(uri).getOrThrow()

        assertEquals("DevBox", res.workstation.name)
        assertTrue(res.tokenStored)
        assertEquals("secret123", mgr.getToken(res.workstation.id))
        assertFalse(mgr.isUnlocked(res.workstation))
        mgr.markUnlocked(res.workstation.id)
        assertTrue(mgr.isUnlocked(res.workstation))

        val llmCfg = mgr.buildLlmConfigForWorkstation(res.workstation, LlmConfig())
        assertEquals("http://192.168.1.42:45160/v1", llmCfg.baseUrl)
        assertEquals("qwen3:14b", llmCfg.modelName)
        assertEquals("secret123", llmCfg.apiKey)

        val mcpCfg = mgr.buildMcpConfigForWorkstation(res.workstation)
        assertNotNull(mcpCfg)
        assertEquals("Bearer secret123", mcpCfg!!.authHeader)
    }

    @Test
    fun dynamicWorkflowEngine_executesPipelineAndEnforcesBudgetCaps() = runTest {
        val engine = DynamicWorkflowEngine(
            toolInvoker = { name, args -> "tool:$name($args)" },
            agentInvoker = { prompt, role, model -> "[$role:${model ?: "default"}] $prompt" }
        )
        val okRes = engine.runScript(
            """
            var gathered = phase("Gather", function() {
              log("starting");
              return callTool("file_list", { path: "." });
            });
            var fanout = parallel([
              { prompt: "audit " + gathered, role: "Security", model: "gemini-3.1-flash-lite" },
              { prompt: "perf " + gathered, role: "Perf" }
            ]);
            pipeline([
              function(x) { return x.join(" | "); },
              function(s) { return "FINAL: " + s; }
            ], fanout);
            """.trimIndent(),
            WorkflowBudget(maxAgents = 4, maxToolCalls = 4)
        )
        assertTrue(okRes.errorMessage ?: "", okRes.success)
        assertEquals(listOf("Gather"), okRes.phasesRun)
        assertEquals(2, okRes.agentsInvoked)
        assertEquals(1, okRes.toolsInvoked)
        assertTrue(okRes.output.contains("FINAL:"))
        assertTrue(okRes.output.contains("gemini-3.1-flash-lite"))

        // Budget cap test: exceeding maxAgents fails cleanly
        val capped = engine.runScript(
            """agent("a"); agent("b"); agent("c");""",
            WorkflowBudget(maxAgents = 2, maxToolCalls = 4)
        )
        assertFalse(capped.success)
        assertTrue(capped.errorMessage.orEmpty().contains("agent budget exceeded", ignoreCase = true))
    }

    @Test
    fun skillEngine_supportsNewDec2026RuntimeCommandsAndSeededSkills() {
        val ws = tempFolder.newFolder("ws_skills")
        val se = SkillEngine(ws)
        val commands = se.listSkills().map { it.command }.toSet()
        assertTrue(commands.containsAll(setOf("btw", "fork", "effort", "theme", "swarm", "boost", "learn", "goal")))

        val btw = se.resolveMultiPrompt("/btw what port does ollama use?")
        assertEquals("btw", btw?.runtimeActionCommand)
        assertEquals("what port does ollama use?", btw?.cleanedUserTask)

        val effort = se.resolveMultiPrompt("/effort extra")
        assertEquals("effort", effort?.runtimeActionCommand)
        assertEquals(ThinkingEffort.EXTRA, ThinkingEffort.fromToken(effort!!.cleanedUserTask))
    }
}
