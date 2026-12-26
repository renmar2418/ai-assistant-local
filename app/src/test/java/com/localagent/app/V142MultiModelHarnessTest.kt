package com.localagent.app

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsDecision
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.guardrails.HookEngine
import com.localagent.app.core.guardrails.PreHookVerdict
import com.localagent.app.core.llm.*
import com.localagent.app.core.model.*
import com.localagent.app.core.multiagent.MultiAgentCoordinator
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.skills.CustomAgentRegistry
import com.localagent.app.core.skills.SkillEngine
import com.localagent.app.core.storage.InMemoryCheckpointStore
import com.localagent.app.core.storage.InMemoryRagStore
import com.localagent.app.core.storage.InMemoryTraceStore
import com.localagent.app.core.tools.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class V142MultiModelHarnessTest {

    @Test
    fun universal14ProviderCatalogDetectsAllKeyPrefixesAndNormalizesUrls() {
        assertEquals(14, CloudProviderCatalog.presets.size)
        assertEquals("anthropic", CloudProviderCatalog.detectFromApiKey("sk-ant-api03-abcdef123456")?.id)
        assertEquals("openrouter", CloudProviderCatalog.detectFromApiKey("sk-or-v1-abcdef123456")?.id)
        assertEquals("gemini", CloudProviderCatalog.detectFromApiKey("AIzaSyDummyKey12345")?.id)
        assertEquals("groq", CloudProviderCatalog.detectFromApiKey("gsk_dummyKey123456")?.id)
        assertEquals("cerebras", CloudProviderCatalog.detectFromApiKey("csk-dummyKey123456")?.id)
        assertEquals("xai", CloudProviderCatalog.detectFromApiKey("xai-dummyKey123456")?.id)
        assertEquals("fireworks", CloudProviderCatalog.detectFromApiKey("fw_dummyKey123456")?.id)
        assertEquals("nvidia", CloudProviderCatalog.detectFromApiKey("nvapi-dummyKey123456")?.id)
        assertEquals("github", CloudProviderCatalog.detectFromApiKey("ghp_dummyKey123456")?.id)
        assertEquals("openai", CloudProviderCatalog.detectFromApiKey("sk-proj-dummyKey123456")?.id)

        assertEquals("https://api.anthropic.com/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://api.anthropic.com"))
        assertEquals("https://api.mistral.ai/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://api.mistral.ai/"))
        assertEquals("https://api.sambanova.ai/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://api.sambanova.ai"))
        assertEquals("https://api.deepseek.com/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://api.deepseek.com"))
        assertEquals("https://api.x.ai/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://api.x.ai"))
        assertEquals("https://api.fireworks.ai/inference/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://api.fireworks.ai"))

        // Backward-compatible SavedCloudProfile migration
        val legacy = SavedCloudProfile(
            presetId = "gemini",
            displayName = "Google AI Studio (Gemini)",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            modelName = "gemini-2.5-flash",
            apiKey = "AIzaTestKey123"
        )
        assertEquals("gemini", legacy.effectiveId())
        val roster = legacy.rosterModels(CloudProviderCatalog.byId("gemini"))
        assertTrue(roster.contains("gemini-2.5-flash"))
        assertTrue(roster.contains("gemini-2.5-pro"))
    }

    @Test
    fun providerHealthTrackerSkipsCoolingRateLimitedKeyImmediately() = runBlocking {
        var nowMs = 1_000_000L
        val tracker = ProviderHealthTracker(clock = { nowMs })
        assertEquals(45L, ProviderHealthTracker.parseRetryAfterSeconds("HTTP 429 [retry-after:45s]: rate limit"))

        var primaryCalls = 0
        var backupCalls = 0
        val primaryClient = object : LlmClient {
            override val providerType = ModelProviderType.OPENAI_COMPATIBLE
            override suspend fun generate(request: LlmRequest): LlmResponse {
                primaryCalls++
                throw IllegalStateException("OpenAI-compatible endpoint HTTP 429 [retry-after:45s]: Too many requests")
            }
        }
        val backupClient = object : LlmClient {
            override val providerType = ModelProviderType.OPENAI_COMPATIBLE
            override suspend fun generate(request: LlmRequest): LlmResponse {
                backupCalls++
                return LlmResponse(content = "OK from Groq", promptTokens = 10, completionTokens = 5)
            }
        }

        val primaryCfg = LlmConfig(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://openrouter.ai/api/v1",
            apiKey = "sk-or-v1-a",
            modelName = "openrouter/free",
            activeCloudPresetId = "openrouter",
            activeCloudProfileId = "openrouter"
        )
        val backupCfg = LlmConfig(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.groq.com/openai/v1",
            apiKey = "gsk_b",
            modelName = "llama-3.3-70b-versatile",
            activeCloudPresetId = "groq",
            activeCloudProfileId = "groq"
        )

        val failover = FailoverLlmClient(
            primaryClient = primaryClient,
            fallbackCandidatesProvider = {
                listOf(FailoverCandidate("groq", "Groq", backupClient, backupCfg))
            },
            autoFailoverEnabled = { true },
            healthTracker = tracker
        )

        // Call 1: hits primary 429 -> marks openrouter cooling for 45s -> succeeds on backup
        val r1 = failover.generate(LlmRequest(listOf(ChatMessage("u1", ChatRole.USER, "hi")), config = primaryCfg))
        assertEquals("OK from Groq", r1.content)
        assertEquals(1, primaryCalls)
        assertEquals(1, backupCalls)
        assertTrue(tracker.isCoolingDown("openrouter"))
        assertEquals(45L, tracker.remainingCooldownSec("openrouter"))

        // Call 2 (10s later): skips cooling openrouter immediately -> 0 wasted primary calls!
        nowMs += 10_000L
        val r2 = failover.generate(LlmRequest(listOf(ChatMessage("u2", ChatRole.USER, "hi again")), config = primaryCfg))
        assertEquals("OK from Groq", r2.content)
        assertEquals(1, primaryCalls)
        assertEquals(2, backupCalls)
        assertEquals(2, tracker.statsFor("groq").totalRequests)
    }

    @Test
    fun multiSkillCompositionProgressiveDisclosureAndDropInClaudeSkillsAndAgentsWork() = runBlocking {
        val ws = Files.createTempDirectory("v142_skills_agents").toFile()
        try {
            // Drop-in `.claude/skills/` and `.claude/agents/` compatibility
            val claudeSkillDir = File(ws, ".claude/skills/ship-it").apply { mkdirs() }
            File(claudeSkillDir, "SKILL.md").writeText(
                """
                ---
                title: Ship It
                description: Run tests and prepare release notes
                ---
                Verify tests and draft changelog.
                """.trimIndent()
            )
            val claudeAgentsDir = File(ws, ".claude/agents").apply { mkdirs() }
            File(claudeAgentsDir, "sec-auditor.md").writeText(
                """
                ---
                name: sec-auditor
                description: Security threat model specialist
                role: FILE_RAG
                model: reasoning
                ---
                Audit every file for injection or auth bugs.
                """.trimIndent()
            )

            val skillEngine = SkillEngine(ws)
            assertNotNull(skillEngine.findByCommand("ship-it"))
            val index = skillEngine.buildCompactSkillIndex()
            assertTrue(index.contains("/grill-me"))
            assertTrue(index.contains("/ship-it"))

            // Multi-skill stacking: `/grill-me` chip + inline `/plan`
            val multi = skillEngine.resolveMultiPrompt(
                rawInput = "/plan build a mobile budget tracker",
                attachedCommands = listOf("grill-me")
            )
            assertNotNull(multi)
            assertEquals(listOf("grill-me", "plan"), multi!!.skills.map { it.command })
            assertTrue(multi.isPlanMode)
            assertTrue(multi.isGrillMe)
            assertTrue(multi.effectivePrompt.contains("[PLAN MODE GATE ACTIVE"))
            assertTrue(multi.effectivePrompt.contains("SKILL 1: /grill-me"))
            assertTrue(multi.effectivePrompt.contains("SKILL 2: /plan"))

            // CustomAgentRegistry loads built-in `.harness/agents/` + drop-in `.claude/agents/`
            val agentReg = CustomAgentRegistry(ws)
            assertNotNull(agentReg.findByName("research-scout"))
            assertNotNull(agentReg.findByName("code-reviewer"))
            val sec = agentReg.findByName("sec-auditor")
            assertNotNull(sec)
            assertEquals("reasoning", sec!!.model)
            assertTrue(agentReg.buildCompactIndex().contains("sec-auditor"))

            // `use_skill` meta-tool loads full instructions on demand
            val tools = createHarnessMetaTools(ws, graphEngineProvider = { error("not needed") }, skillEngine = skillEngine, customAgentRegistry = agentReg)
            val useSkillTool = tools.first { it.definition.name == "use_skill" }
            val loaded = useSkillTool.execute("""{"command":"ship-it"}""", ToolExecutionContext("t1", PermissionPolicy()))
            assertTrue(loaded.success)
            assertTrue(loaded.output.contains("Verify tests and draft changelog."))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun hookEngineAndPlanModeGateEnforceControlsDeterministically() = runBlocking {
        val ws = Files.createTempDirectory("v142_hooks_plan").toFile()
        try {
            val hooks = HookEngine(ws)
            assertTrue(hooks.hooksFile!!.exists())

            val badShell = ToolCallRequest("tc-1", "terminal_exec", """{"command":"rm -rf /"}""")
            val verdict = hooks.evaluatePreToolUse(badShell)
            assertTrue(verdict is PreHookVerdict.Deny)

            val registry = ToolRegistry().apply {
                val fm = FileAccessManager(null, ws)
                registerAll(createFileTools(fm))
                registerAll(createTerminalTools(TerminalSessionManager(null, ws)))
                registerAll(createHarnessMetaTools(ws, graphEngineProvider = { error("unused") }))
            }
            val controls = ControlsNode(registry, FileAccessManager(null, ws), hooks)

            // Even in UNRESTRICTED mode, HookEngine denies `rm -rf /`
            val unrestrictedState = AgentGraphState(
                threadId = "t-hook",
                traceId = "tr-1",
                userPrompt = "test",
                policy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED, planGateActive = false)
            )
            val hookDecision = controls.evaluate(unrestrictedState, badShell)
            assertTrue(hookDecision is ControlsDecision.Deny)

            // In Plan Mode (`planGateActive = true`) even under UNRESTRICTED:
            // Read-only tools (`file_list`, `update_plan`, `use_skill`) are ALLOWED,
            // while mutating tools (`file_write`, `terminal_exec`) REQUIRE APPROVAL!
            val planState = unrestrictedState.copy(policy = unrestrictedState.policy.copy(planGateActive = true))
            assertTrue(controls.evaluate(planState, ToolCallRequest("c1", "file_list", """{"path":"."}""")) is ControlsDecision.Allow)
            assertTrue(controls.evaluate(planState, ToolCallRequest("c2", "use_skill", """{"command":"plan"}""")) is ControlsDecision.Allow)
            val writeGate = controls.evaluate(planState, ToolCallRequest("c3", "file_write", """{"path":"a.txt","content":"hi"}"""))
            assertTrue(writeGate is ControlsDecision.RequireApproval)
            assertTrue((writeGate as ControlsDecision.RequireApproval).approval.reason.contains("Plan Mode"))

            // PostToolUse audit log
            hooks.recordPostToolUse(ToolCallRequest("c4", "file_write", """{"path":"a.txt"}"""), true, "Wrote a.txt")
            val audit = File(ws, ".harness/hook_audit.log")
            assertTrue(audit.exists())
            assertTrue(audit.readText().contains("file_write"))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun contextPinResolverAndPerTurnModelOverrideAndMultiApiTeamWork() = runBlocking {
        val ws = Files.createTempDirectory("v142_pins_team").toFile()
        try {
            File(ws, "spec.md").writeText("Tsunami V2 fork steerer is 28.6mm alloy/carbon.")
            File(ws, "AGENTS.md").writeText("- Always cite exact specs.")
            val fm = FileAccessManager(null, ws)
            val term = TerminalSessionManager(null, ws)
            term.runCommand("pwd", source = "user")
            val browser = BrowserController()
            val rag = HybridRagEngine(InMemoryRagStore())
            rag.ingestText("Fork Guide", "Tsunami SNM200 fork weighs 420g in carbon.", "guide.txt")
            val registry = ToolRegistry()

            val resolver = ContextPinResolver(ws, fm, term, browser, rag, registry)
            val resolved = resolver.resolvePins(
                pins = listOf(
                    ComposerContextPin("p1", ContextPinType.FILE, "@spec.md", "spec.md"),
                    ComposerContextPin("p2", ContextPinType.TERMINAL, "@terminal", "terminal"),
                    ComposerContextPin("p3", ContextPinType.MEMORY, "@memory", "memory"),
                    ComposerContextPin("p4", ContextPinType.RAG_DOC, "@rag:Fork Guide", "Fork Guide")
                ),
                policy = PermissionPolicy(),
                userQuery = "fork weight"
            )
            assertEquals(4, resolved.resolvedLabels.size)
            assertTrue(resolved.block.contains("28.6mm"))
            assertTrue(resolved.block.contains("420g"))
            assertTrue(resolved.block.contains("Always cite exact specs"))

            // Per-turn `llmConfigOverride` isolation + Multi-API Team round-robin distribution
            val seenModels = mutableListOf<String>()
            val capturingClient = object : LlmClient {
                override val providerType = ModelProviderType.OPENAI_COMPATIBLE
                override suspend fun generate(request: LlmRequest): LlmResponse {
                    synchronized(seenModels) { seenModels.add(request.config.modelName) }
                    return LlmResponse(content = "Reply from ${request.config.modelName}")
                }
            }
            val globalCfg = LlmConfig(providerType = ModelProviderType.OPENAI_COMPATIBLE, modelName = "default-model")
            val engine = AgentGraphEngine(
                llmClientProvider = { capturingClient },
                llmConfigProvider = { globalCfg },
                toolRegistry = registry,
                checkpointStore = InMemoryCheckpointStore(),
                traceStore = InMemoryTraceStore(),
                workspaceDir = ws,
                fileAccessManager = fm
            )

            // 1) Single-turn @model override leaves globalCfg untouched and stamps `modelLabel`
            val overrideCfg = globalCfg.copy(modelName = "gemini-2.5-pro")
            val events = engine.startRun(
                threadId = "t-override",
                userPrompt = "hello",
                policy = PermissionPolicy(executionStyle = ExecutionStyle.FAST),
                llmConfigOverride = overrideCfg
            ).toList()
            val assistant = events.filterIsInstance<GraphStreamEvent.AssistantMessage>().last().message
            assertEquals("gemini-2.5-pro", assistant.modelLabel)
            assertEquals("default-model", globalCfg.modelName)

            // 2) Multi-API Team distributes across 2 connected Cloud targets
            seenModels.clear()
            val targets = listOf(
                SelectableModelTarget("cloud:gemini:gemini-2.5-flash", "gemini/gemini-2.5-flash", "gemini-2.5-flash", "Gemini", ModelProviderType.OPENAI_COMPATIBLE, "gemini", "gemini", "gemini-2.5-flash"),
                SelectableModelTarget("cloud:groq:llama-3.3-70b-versatile", "groq/llama-3.3-70b-versatile", "llama-3.3-70b-versatile", "Groq", ModelProviderType.OPENAI_COMPATIBLE, "groq", "groq", "llama-3.3-70b-versatile")
            )
            val coordinator = MultiAgentCoordinator(
                graphEngine = engine,
                traceStore = InMemoryTraceStore(),
                llmConfigProvider = { globalCfg },
                selectableCloudTargetsProvider = { targets },
                configResolver = { t, base -> base.copy(modelName = t.modelName) }
            )
            val teamEvents = coordinator.runTeam(
                parentThreadId = "t-team",
                userPrompt = "Inspect workspace files and run a terminal command",
                policy = PermissionPolicy(executionStyle = ExecutionStyle.FAST)
            ).toList()
            assertTrue(teamEvents.any { it is GraphStreamEvent.RunCompleted })
            assertTrue(seenModels.contains("gemini-2.5-flash"))
            assertTrue(seenModels.contains("llama-3.3-70b-versatile"))
        } finally {
            ws.deleteRecursively()
        }
    }
}
