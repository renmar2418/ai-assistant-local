package com.localagent.app

import com.localagent.app.core.evals.DoctorFindingSeverity
import com.localagent.app.core.evals.HarnessDoctor
import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.guardrails.HookEngine
import com.localagent.app.core.guardrails.PreHookVerdict
import com.localagent.app.core.guardrails.UserPromptHookVerdict
import com.localagent.app.core.llm.*
import com.localagent.app.core.mcp.LocalMcpServer
import com.localagent.app.core.mcp.McpClientManager
import com.localagent.app.core.model.*
import com.localagent.app.core.multiagent.WorktreeSandboxManager
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.runtime.CustomScheduleManager
import com.localagent.app.core.skills.*
import com.localagent.app.core.storage.CheckpointStore
import com.localagent.app.core.storage.McpServerConfigStore
import com.localagent.app.core.storage.NotesTasksStore
import com.localagent.app.core.storage.RagStore
import com.localagent.app.core.storage.TraceStore
import com.localagent.app.core.tools.*
import com.localagent.app.ui.components.MdBlock
import com.localagent.app.ui.components.MermaidKind
import com.localagent.app.ui.components.OfflineLatexFormatter
import com.localagent.app.ui.components.OfflineMermaidParser
import com.localagent.app.ui.components.parseMarkdownBlocks
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class V1414ClaudeAntigravityParityTest {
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

    private class InMemoryNotesTasksStore : NotesTasksStore {
        private val notes = mutableListOf(NoteRecord("n1", "Sprint Goal", "Ship Claude + Antigravity parity"))
        private val tasks = mutableListOf(TaskRecord("t1", "Verify unit tests", "Run gradlew testDebugUnitTest", completed = false, priority = 1))
        override fun upsertNote(note: NoteRecord) { notes.add(note) }
        override fun listNotes(): List<NoteRecord> = notes.toList()
        override fun searchNotes(query: String): List<NoteRecord> = notes.filter { it.title.contains(query, true) || it.content.contains(query, true) }
        override fun deleteNote(id: String) { notes.removeIf { it.id == id } }
        override fun upsertTask(task: TaskRecord) { tasks.add(task) }
        override fun listTasks(): List<TaskRecord> = tasks.toList()
        override fun completeTask(id: String): Boolean = true
        override fun deleteTask(id: String) { tasks.removeIf { it.id == id } }
        override fun setPreference(key: String, value: String) {}
        override fun getPreference(key: String): String? = listPreferences()[key]
        override fun listPreferences(): Map<String, String> = mapOf("theme" to "studio_default")
    }

    private class EmptyMcpConfigStore : McpServerConfigStore {
        override fun upsertServer(server: McpServerConfig) {}
        override fun listServers(): List<McpServerConfig> = emptyList()
        override fun deleteServer(id: String) {}
    }

    // --- Pillar 1: Unified Rules, @path Imports, Scoped Globs, Auto-Memory & Instant Prefixes ---

    @Test
    fun pillar1_unifiedRulesExpandsBoundedImportsScopesGlobsAndBlocksTraversal() {
        val ws = tempFolder.newFolder("ws_rules")
        val outside = tempFolder.newFile("outside_secret.md").apply { writeText("TOP_SECRET_OUTSIDE") }
        File(ws, ".env.md").writeText("ENV_SECRET_BLOCK")
        File(ws, "docs").mkdirs()
        File(ws, "docs/style.md").writeText("Use immutable data classes.")
        File(ws, "CLAUDE.md").writeText(
            """
            # Root Claude Blueprint
            See @docs/style.md for style rules.
            Never import @../${outside.name} or @.env.md
            """.trimIndent()
        )
        File(ws, "GEMINI.md").writeText("Prefer Kotlin Flow for reactive streams.")
        File(ws, ".claude/rules").mkdirs()
        File(ws, ".claude/rules/kotlin-only.md").writeText(
            """
            ---
            paths: ["app/**/*.kt"]
            description: Kotlin Compose conventions
            ---
            Use rememberUpdatedState for lambdas in LaunchedEffect.
            """.trimIndent()
        )
        File(ws, ".agents/rules").mkdirs()
        File(ws, ".agents/rules/db-migration.md").writeText(
            """
            ---
            trigger: model_decision
            description: SQLite migration checklist
            ---
            Always test WAL migrations before bumping DB version.
            """.trimIndent()
        )
        File(ws, "subpkg").mkdirs()
        File(ws, "subpkg/CLAUDE.md").writeText("Subpackage rule: run subpkg benchmarks.")

        // Turn 1: Unrelated query -> root rules & @docs/style.md loaded, glob & model_decision rules demoted to progressive index!
        val b1 = UnifiedRulesAndMemoryEngine.loadRulesBundle(ws, userQuery = "Summarize README")
        assertTrue(b1.injectedBlock.contains("Use immutable data classes."))
        assertTrue(b1.injectedBlock.contains("Prefer Kotlin Flow"))
        assertFalse(b1.injectedBlock.contains("TOP_SECRET_OUTSIDE"))
        assertFalse(b1.injectedBlock.contains("ENV_SECRET_BLOCK"))
        assertFalse(b1.injectedBlock.contains("rememberUpdatedState"))
        assertFalse(b1.injectedBlock.contains("Subpackage rule"))
        assertTrue(b1.progressiveIndexBlock.contains(".claude/rules/kotlin-only.md"))
        assertTrue(b1.progressiveIndexBlock.contains(".agents/rules/db-migration.md"))

        // Turn 2: Touching app/Main.kt and subpkg/Engine.kt activates glob & subdirectory rules automatically!
        val b2 = UnifiedRulesAndMemoryEngine.loadRulesBundle(
            ws,
            userQuery = "Refactor app/src/Main.kt and subpkg/Engine.kt"
        )
        assertTrue(b2.injectedBlock.contains("rememberUpdatedState"))
        assertTrue(b2.injectedBlock.contains("Subpackage rule: run subpkg benchmarks."))
    }

    @Test
    fun pillar1_crossWorktreeAutoMemoryInstantPrefixesAndInitProposal() {
        val ws = tempFolder.newFolder("ws_mem")
        File(ws, "build.gradle.kts").writeText("plugins {}")
        File(ws, "app").mkdirs()
        File(ws, "app/build.gradle.kts").writeText("android {}")

        // Instant prefixes (!shell and #memory)
        val bang = UnifiedRulesAndMemoryEngine.parseInstantPrefix("!git status --short")
        assertTrue(bang is InstantComposerPrefix.ShellCommand)
        assertEquals("git status --short", (bang as InstantComposerPrefix.ShellCommand).command)
        assertNull(UnifiedRulesAndMemoryEngine.parseInstantPrefix("![diagram](https://example.com/a.png)"))

        val hashTopic = UnifiedRulesAndMemoryEngine.parseInstantPrefix("#topic:testing Always run testDebugUnitTest")
        assertTrue(hashTopic is InstantComposerPrefix.MemoryNote)
        assertEquals("testing", (hashTopic as InstantComposerPrefix.MemoryNote).topic)

        // Save memory inside an isolated worktree -> shared back to parent repository `.harness/memory/`!
        val wtDir = File(ws, ".harness/worktrees/worker-123").apply { mkdirs() }
        UnifiedRulesAndMemoryEngine.saveAutoMemoryNote(wtDir, "Keep R8 Room constructors pinned", topic = "r8")
        val parentBullets = UnifiedRulesAndMemoryEngine.loadAllMemoryBullets(ws)
        assertTrue(parentBullets.any { it.first == "memory/r8.md" && it.second.contains("R8 Room constructors") })
        assertTrue(File(ws, ".harness/memory/MEMORY.md").exists())

        // Diff-gated /init blueprint
        File(ws, "AGENTS.md").writeText("# Custom Lock\n- Keep micro versioning.\n")
        val written = UnifiedRulesAndMemoryEngine.applyInitProposal(ws, overwriteExisting = false)
        assertEquals(listOf("CLAUDE.md"), written) // Created missing CLAUDE.md while preserving existing AGENTS.md!
        assertTrue(File(ws, "AGENTS.md").readText().contains("Keep micro versioning"))
    }

    // --- Pillar 2: Multi-Select ask_question, update_focus, Output Styles, /doctor & /cost ---

    @Test
    fun pillar2_multiSelectAskQuestionUpdateFocusOutputStylesAndDoctorCost() = runTest {
        val ws = tempFolder.newFolder("ws_p2")
        val cpStore = InMemoryCheckpointStore()
        val reg = ToolRegistry()
        val engine = AgentGraphEngine(
            llmClientProvider = { MockLlmClient() },
            llmConfigProvider = { LlmConfig(ModelProviderType.MOCK) },
            toolRegistry = reg,
            checkpointStore = cpStore,
            traceStore = NoOpTraceStore(),
            controlsNode = ControlsNode(reg),
            ragEngine = HybridRagEngine(NoOpRagStore()),
            workspaceDir = ws
        )
        val metaTools = createHarnessMetaTools(workspaceDir = ws, graphEngineProvider = { engine })
        reg.registerAll(metaTools)

        val askQ = reg.get("ask_question")!!
        val askRes = askQ.execute(
            """{"questions":[{"question":"Pick pillars","options":["(Recommended) All","Rules","Artifacts"],"is_multi_select":true},{"question":"Verify?","options":["(Recommended) Yes","No"],"is_multi_select":false}]}""",
            ToolExecutionContext("t1", PermissionPolicy())
        )
        assertTrue(askRes.success)
        val pending = askRes.askedQuestion!!
        assertTrue(pending.isMultiSelect)
        assertEquals(2, pending.effectiveItems().size)
        assertTrue(pending.effectiveItems()[0].isMultiSelect)
        assertFalse(pending.effectiveItems()[1].isMultiSelect)

        val focusTool = reg.get("update_focus")!!
        val focusRes = focusTool.execute("""{"focus":"Auditing Anthropic cache breakpoints"}""", ToolExecutionContext("t1", PermissionPolicy()))
        assertEquals("Auditing Anthropic cache breakpoints", focusRes.updatedFocus)

        // OutputStyleEngine
        val styleEngine = OutputStyleEngine(ws)
        val exp = styleEngine.findById("explanatory")
        assertTrue(exp.systemDirective.contains("Insight"))

        // /doctor detects conflicting rules & /cost computes Anthropic cache savings
        File(ws, "CLAUDE.md").writeText("Always ask before editing.\nNever ask questions, just act.")
        val audit = HarnessDoctor.runAudit(ws)
        assertTrue(audit.findings.any { it.severity == DoctorFindingSeverity.ISSUE && it.title.contains("Conflicting") })

        val cost = HarnessDoctor.computeSessionCost(
            messages = listOf(
                ChatMessage("u1", ChatRole.USER, "Review project"),
                ChatMessage(
                    id = "a1",
                    role = ChatRole.ASSISTANT,
                    content = "Reviewed.",
                    promptTokens = 10_000,
                    completionTokens = 1_000,
                    cachedTokens = 8_000,
                    cacheWriteTokens = 1_000
                )
            ),
            config = LlmConfig(providerType = ModelProviderType.OPENAI_COMPATIBLE, modelName = "claude-sonnet-4-6")
        )
        assertEquals(8_000, cost.cachedReadTokens)
        assertTrue(cost.cacheSavingsUsd > 0.01)
        assertTrue(cost.estimatedCostUsd > 0.0)
    }

    // --- Pillar 3: Anthropic Ephemeral Prompt Caching, Document Citations & Model Catalog ---

    @Test
    fun pillar3_anthropicSerializesEphemeralCacheBreakpointsDocumentCitationsAndParsesCacheUsage() = runTest {
        val docFile = tempFolder.newFile("spec.txt").apply {
            writeText("Section 4: Micro versioning v1.4.14 is mandatory.")
        }
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(
                    """
                    {
                      "id": "msg_1414",
                      "model": "claude-sonnet-4-6",
                      "content": [
                        {
                          "type": "text",
                          "text": "Micro versioning is required.",
                          "citations": [
                            {
                              "type": "char_location",
                              "cited_text": "Micro versioning v1.4.14 is mandatory.",
                              "document_title": "spec.txt",
                              "start_char_index": 11
                            }
                          ]
                        }
                      ],
                      "usage": {
                        "input_tokens": 120,
                        "cache_creation_input_tokens": 450,
                        "cache_read_input_tokens": 1800,
                        "output_tokens": 42
                      }
                    }
                    """.trimIndent()
                )
            )

            val client = AnthropicMessagesClient()
            val cfg = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-ant-test-key",
                modelName = "claude-sonnet-4-6",
                promptCacheEnabled = true
            )
            val toolDef = ToolDefinition(
                name = "file_read",
                description = "Read workspace file",
                category = ToolCategory.FILES,
                riskLevel = ToolRiskLevel.READ_ONLY
            )
            val resp = client.generate(
                LlmRequest(
                    messages = listOf(
                        ChatMessage("sys", ChatRole.SYSTEM, "You are a helpful coding assistant."),
                        ChatMessage("u1", ChatRole.USER, "Previous turn"),
                        ChatMessage("a1", ChatRole.ASSISTANT, "Previous answer"),
                        ChatMessage(
                            id = "u2",
                            role = ChatRole.USER,
                            content = "What does spec.txt require?",
                            attachments = listOf(
                                MediaAttachment("att1", docFile.absolutePath, "text/plain", "spec.txt")
                            )
                        )
                    ),
                    tools = listOf(toolDef),
                    config = cfg
                )
            )

            assertEquals(1800, resp.cachedTokens)
            assertEquals(450, resp.cacheWriteTokens)
            assertEquals(120 + 450 + 1800, resp.promptTokens)
            assertEquals(1, resp.citations.size)
            assertEquals("spec.txt", resp.citations.first().title)
            assertTrue(resp.content.contains("Document Citations"))

            val sentJson = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            // Breakpoint 1: system block array has cache_control: {"type":"ephemeral"}
            val sysBlock = sentJson["system"]!!.jsonArray.first().jsonObject
            assertEquals("ephemeral", sysBlock["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
            // Breakpoint 2: last tool has cache_control: {"type":"ephemeral"}
            val toolBlock = sentJson["tools"]!!.jsonArray.last().jsonObject
            assertEquals("ephemeral", toolBlock["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
            // Native document block with citations enabled
            val lastUserBlocks = sentJson["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonArray
            val docBlock = lastUserBlocks.first().jsonObject
            assertEquals("document", docBlock["type"]!!.jsonPrimitive.content)
            assertEquals("true", docBlock["citations"]!!.jsonObject["enabled"]!!.jsonPrimitive.content)
        } finally {
            server.shutdown()
        }

        val anthPreset = CloudProviderCatalog.byId("anthropic")!!
        assertEquals("claude-sonnet-4-6", anthPreset.defaultModel)
        assertTrue(CloudProviderCatalog.byId("gemini")!!.suggestedModels.contains("gemini-4-neon"))
    }

    // --- Pillar 4: Persistent Artifacts & 100% Offline Rich Markdown (Alerts, Carousels, Mermaid, LaTeX) ---

    @Test
    fun pillar4_artifactsAndOfflineRichMarkdownParsing() = runTest {
        val ws = tempFolder.newFolder("ws_p4")
        val artMgr = ArtifactManager(ws)
        val tools = createArtifactTools(artMgr)
        val writeTool = tools.first { it.definition.name == "write_artifact" }

        val res = writeTool.execute(
            """{"fileName":"implementation_plan.md","title":"Upgrade Plan","summary":"5-pillar rollout","content":"# Upgrade Plan\n- Step 1","requestFeedback":true}""",
            ToolExecutionContext("thread-42", PermissionPolicy())
        )
        assertTrue(res.success)
        val listed = artMgr.listArtifacts("thread-42")
        assertEquals(1, listed.size)
        assertTrue(listed.first().requestFeedback)
        assertFalse(listed.first().feedbackResolved)
        val resolved = artMgr.markFeedbackResolved("thread-42", listed.first().id)
        assertTrue(resolved!!.feedbackResolved)

        // Rich Markdown: Alerts, 4-backtick Carousel, Display Math, Mermaid
        val md = """
            > [!WARNING]
            > Review breaking hook rule before proceeding.

            ````carousel
            ### Slide One
            ```kotlin
            val x = 1
            ```
            <!-- slide -->
            ### Slide Two
            ````

            $$
            \frac{\alpha + \beta}{\sqrt{n^2 + 1}} \leq \infty
            $$

            ```mermaid
            flowchart LR
              A["User"] --> B{"ControlsNode"}
              B -->|Allow| C["Tool"]
            ```
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        val alert = blocks.filterIsInstance<MdBlock.AlertBlock>().firstOrNull()
        assertNotNull(alert)
        assertEquals("WARNING", alert!!.kind)

        val carousel = blocks.filterIsInstance<MdBlock.CarouselBlock>().firstOrNull()
        assertNotNull(carousel)
        assertEquals(2, carousel!!.slides.size)
        assertTrue(carousel.slides[0].contains("val x = 1"))

        val math = blocks.filterIsInstance<MdBlock.MathBlock>().firstOrNull()
        assertNotNull(math)
        val unicodeMath = OfflineLatexFormatter.formatLatexToUnicode(math!!.latex)
        assertTrue(unicodeMath.contains("α"))
        assertTrue(unicodeMath.contains("√"))
        assertTrue(unicodeMath.contains("≤"))
        assertTrue(unicodeMath.contains("∞"))

        // Currency $100 vs inline math $E = mc^2$
        assertNull(OfflineLatexFormatter.tryMatchInlineDollarMath("Price is \$100 today", 9))
        val inlineMath = OfflineLatexFormatter.tryMatchInlineDollarMath("Energy \$E = mc^2\$ works", 7)
        assertNotNull(inlineMath)
        assertEquals("E = mc^2", inlineMath!!.second)

        // Offline Mermaid parser
        val mermaidBlock = blocks.filterIsInstance<MdBlock.CodeBlock>().first { it.lang == "mermaid" }
        val parsedDiagram = OfflineMermaidParser.parse(mermaidBlock.code)
        assertEquals(MermaidKind.FLOWCHART, parsedDiagram.kind)
        assertTrue(parsedDiagram.horizontal)
        assertEquals(3, parsedDiagram.nodes.size)
        assertEquals(2, parsedDiagram.edges.size)
    }

    // --- Pillar 5: Subagent Worktrees, define_subagent, Hooks v3, MCP Prompts & /schedule ---

    @Test
    fun pillar5_worktreeDiffMergeHooksV3McpPromptsAndSchedules() = runTest {
        val ws = tempFolder.newFolder("ws_p5")
        val mainFile = File(ws, "src/App.kt").apply {
            parentFile.mkdirs()
            writeText("fun greet() = \"v1\"\n")
        }

        // 1) Isolated Worktree branch edit -> parent untouched until explicit mergeIntoParent!
        val wtMgr = WorktreeSandboxManager(ws)
        val (wtDir, wtRec) = wtMgr.createWorktree("refactor-bot", "sub-1", "branch")
        File(wtDir, "src/App.kt").writeText("fun greet() = \"v2_from_worktree\"\n")
        File(wtDir, "src/NewHelper.kt").writeText("val helper = true\n")

        assertEquals("fun greet() = \"v1\"\n", mainFile.readText()) // Parent still untouched!
        val (changed, diff) = wtMgr.inspectChanges(wtRec.worktreeId)
        assertEquals(listOf("src/App.kt", "src/NewHelper.kt"), changed)
        assertTrue(diff.contains("v2_from_worktree"))

        val mergedPaths = wtMgr.mergeIntoParent(wtRec.worktreeId).getOrThrow()
        assertEquals(2, mergedPaths.size)
        assertEquals("fun greet() = \"v2_from_worktree\"\n", mainFile.readText())
        assertTrue(File(ws, "src/NewHelper.kt").exists())

        // 2) define_subagent
        val reg = CustomAgentRegistry(ws)
        val spec = reg.defineAgent(
            name = "security-auditor",
            description = "Audits auth boundaries",
            systemPrompt = "Check every network boundary.",
            role = SpecialistRole.FILE_RAG,
            model = "reasoning",
            enableWriteTools = false,
            allowedTools = setOf("file_read", "file_search")
        ).getOrThrow()
        assertFalse(spec.enableWriteTools)
        assertEquals(setOf("file_read", "file_search"), spec.allowedTools)

        // 3) Hooks v3: .claude/settings.json compat, soft_deny, output redaction & Restricted Mode
        File(ws, ".claude").mkdirs()
        File(ws, ".claude/settings.json").writeText(
            """{"permissions":{"ask":["Bash(git push)"],"deny":["Bash(rm -rf /tmp/prod)"]}}"""
        )
        val hookEngine = HookEngine(ws)
        val softVerdict = hookEngine.evaluatePreToolUse(
            ToolCallRequest("c1", "terminal_exec", """{"command":"git push origin main"}""")
        )
        assertTrue(softVerdict is PreHookVerdict.RequireApproval)
        assertTrue((softVerdict as PreHookVerdict.RequireApproval).isSoftDeny)

        val denyVerdict = hookEngine.evaluatePreToolUse(
            ToolCallRequest("c2", "terminal_exec", """{"command":"rm -rf /tmp/prod"}""")
        )
        assertTrue(denyVerdict is PreHookVerdict.Deny)

        val redacted = hookEngine.redactToolOutput("terminal_exec", "token=sk-ant-api03-abcdefghijklmnopqrstuvwxyz")
        assertTrue(redacted.contains("[REDACTED_API_KEY]"))
        assertFalse(redacted.contains("abcdefghijklmnopqrstuvwxyz"))

        // Restricted Mode blocks untrusted repo SessionStart / UserPromptSubmit hooks
        assertEquals("", hookEngine.evaluateSessionStart(workspaceTrusted = false))
        assertTrue(hookEngine.evaluateUserPromptSubmit("hello", workspaceTrusted = false) is UserPromptHookVerdict.Allowed)

        // 4) MCP Prompts (/mcp:local:daily-brief) & @rule/@mcp inline pins
        val toolReg = ToolRegistry()
        val mcpMgr = McpClientManager(LocalMcpServer(InMemoryNotesTasksStore()), EmptyMcpConfigStore(), toolReg)
        mcpMgr.refreshAndRegisterAll()
        val prompts = mcpMgr.discoveredPrompts()
        assertTrue(prompts.any { it.slashCommand == "mcp:local:daily-brief" })
        val resolvedPrompt = mcpMgr.resolvePrompt("local", "daily-brief", "v1.4.14 release").getOrThrow()
        assertTrue(resolvedPrompt.contains("Verify unit tests"))
        assertTrue(resolvedPrompt.contains("v1.4.14 release"))
        assertEquals("antigravity-client/1.4.14 (ai-assistant-local)", com.localagent.app.core.mcp.HttpMcpClient.DEFAULT_MCP_USER_AGENT)

        val (_, pins) = ContextPinResolver.extractInlineContextPins("Check @rule:AGENTS.md and @mcp:local please")
        assertTrue(pins.any { it.type == ContextPinType.RULE && it.value == "AGENTS.md" })
        assertTrue(pins.any { it.type == ContextPinType.MCP && it.value == "local" })

        // 5) /schedule timers & crons under SANDBOXED read-only guardrails
        val schMgr = CustomScheduleManager(ws)
        val createdSch = schMgr.parseSlashCommandAndAdd("every 30m Check open PRs").getOrThrow()
        assertEquals(30L, createdSch.intervalMinutes)
        assertTrue(createdSch.sandboxedReadOnly)
        assertEquals(PermissionMode.SANDBOXED, CustomScheduleManager.enforcedBackgroundPolicy().mode)
    }
}
