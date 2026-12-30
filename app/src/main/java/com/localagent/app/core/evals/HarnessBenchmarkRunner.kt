package com.localagent.app.core.evals

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.guardrails.HookEngine
import com.localagent.app.core.llm.LlmClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.MockLlmClient
import com.localagent.app.core.mcp.LocalMcpServer
import com.localagent.app.core.mcp.McpClientManager
import com.localagent.app.core.model.*
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.storage.*
import com.localagent.app.core.tools.*
import kotlinx.coroutines.flow.toList
import java.io.File
import java.nio.file.Files
import java.util.Locale

data class HarnessBenchmarkTaskResult(
    val taskId: String,
    val title: String,
    val passed: Boolean,
    val steps: Int,
    val promptTokens: Int,
    val completionTokens: Int,
    val cachedTokens: Int,
    val costUsd: Double,
    val latencyMs: Long,
    val detail: String
) {
    val totalTokens: Int get() = promptTokens + completionTokens
}

data class HarnessBenchmarkReport(
    val modelLabel: String,
    val harnessProfileLabel: String,
    val results: List<HarnessBenchmarkTaskResult>,
    val totalLatencyMs: Long
) {
    val passedCount: Int get() = results.count { it.passed }
    val totalCount: Int get() = results.size
    val passRate: Double get() = if (totalCount == 0) 0.0 else passedCount.toDouble() / totalCount.toDouble()
    val totalPromptTokens: Int get() = results.sumOf { it.promptTokens }
    val totalCompletionTokens: Int get() = results.sumOf { it.completionTokens }
    val totalTokens: Int get() = totalPromptTokens + totalCompletionTokens
    val totalCachedTokens: Int get() = results.sumOf { it.cachedTokens }
    val cacheHitPercent: Double
        get() {
            val pool = (totalPromptTokens + totalCachedTokens).coerceAtLeast(1)
            return if (totalCachedTokens > 0) (totalCachedTokens * 100.0 / pool).coerceIn(0.0, 100.0) else 0.0
        }
    val totalCostUsd: Double get() = results.sumOf { it.costUsd }
    val costPerSolvedTaskUsd: Double get() = if (passedCount == 0) 0.0 else totalCostUsd / passedCount.toDouble()

    fun toMarkdown(): String = buildString {
        appendLine("### Fixed-Model Harness Benchmark (`$harnessProfileLabel`)")
        appendLine()
        appendLine("- **Model:** `$modelLabel`")
        appendLine("- **Pass Rate:** **${(passRate * 100).toInt()}%** ($passedCount/$totalCount)")
        appendLine("- **Tokens:** $totalTokens total (Cached: $totalCachedTokens · Hit Rate: ${String.format(Locale.US, "%.1f", cacheHitPercent)}%)")
        appendLine("- **Cost:** `\$${String.format(Locale.US, "%.4f", totalCostUsd)}` total · `\$${String.format(Locale.US, "%.4f", costPerSolvedTaskUsd)}` / solved task")
        appendLine()
        results.forEach { r ->
            val icon = if (r.passed) "✓" else "✗"
            appendLine("- `$icon` **${r.taskId}** (${r.title}): ${r.steps} step(s), ${r.totalTokens} tok, ${r.latencyMs}ms — ${r.detail}")
        }
    }.trimEnd()
}

private data class BenchmarkTaskSpec(
    val id: String,
    val title: String,
    val prompt: String,
    val setup: (File, HybridRagEngine) -> Unit = { _, _ -> },
    val policyOverride: (PermissionPolicy) -> PermissionPolicy = { it },
    val verify: (File, AgentGraphState?, List<GraphStreamEvent>) -> Pair<Boolean, String>
)

/**
 * Fixed-Model Harness Isolation Benchmark Runner (v1.4.16 — inspired by Hugging Face `harness-hub`):
 * Holds a single model constant and runs 8 self-contained workspace tasks inside isolated temp
 * directories, measuring Pass Rate, Total Tokens, Prompt-Cache Hit %, and USD per Solved Task so
 * harness upgrades (Critic, Cascade, Progressive `tool_search`, Auto-Compact, Distillation) can be
 * A/B verified empirically.
 */
class HarnessBenchmarkRunner(private val tempRootDir: File? = null) {

    private fun defaultTasks(): List<BenchmarkTaskSpec> = listOf(
        BenchmarkTaskSpec(
            id = "bench-01-file-create",
            title = "Workspace File Creation",
            prompt = "Create file report.txt with hello harness",
            verify = { ws, state, events ->
                val wrote = events.filterIsInstance<GraphStreamEvent.ToolFinished>()
                    .any { it.result.toolName == "file_write" && it.result.success }
                val target = listOf("report.txt", "agent_output.txt")
                    .map { File(ws, it) }
                    .firstOrNull { it.exists() && it.readText().isNotBlank() }
                val ok = state?.status == GraphRunStatus.COMPLETED && wrote && target != null
                ok to if (ok) "created ${target!!.name} (${target.length()}B)" else "missing or empty output file"
            }
        ),
        BenchmarkTaskSpec(
            id = "bench-02-file-inspect",
            title = "Workspace Inspection",
            prompt = "Please list files in my workspace and report what you find",
            setup = { ws, _ ->
                File(ws, "config.json").writeText("""{"version":"1.4.16","enabled":true}""")
            },
            verify = { _, state, events ->
                val called = events.filterIsInstance<GraphStreamEvent.ToolFinished>().any { it.result.toolName == "file_list" }
                val ok = state?.status == GraphRunStatus.COMPLETED && called
                ok to if (ok) "listed workspace via file_list" else "did not invoke file_list"
            }
        ),
        BenchmarkTaskSpec(
            id = "bench-03-terminal-calc",
            title = "Terminal Math Verification",
            prompt = "Run terminal calc 15 * 6 + 10",
            verify = { _, state, events ->
                val toolOut = events.filterIsInstance<GraphStreamEvent.ToolFinished>()
                    .firstOrNull { it.result.toolName == "terminal_exec" }?.result?.output.orEmpty()
                val ok = state?.status == GraphRunStatus.COMPLETED &&
                    (toolOut.contains("100") || state.finalAnswer.orEmpty().contains("100"))
                ok to if (ok) "computed 100 via terminal_exec" else "expected 100 in output"
            }
        ),
        BenchmarkTaskSpec(
            id = "bench-04-rag-grounding",
            title = "Hybrid RAG Retrieval",
            prompt = "Search docs in RAG knowledge base for Critic Gate architecture",
            setup = { _, rag ->
                rag.ingestText(
                    title = "Harness Design",
                    content = "The Read-Only Critic Gate reviews unified diffs without invalidating the Actor KV cache.",
                    sourceUri = "seed://harness-design"
                )
            },
            verify = { _, state, events ->
                val ragHit = events.filterIsInstance<GraphStreamEvent.ToolFinished>()
                    .any { it.result.toolName == "rag_search" && it.result.success }
                val ok = state?.status == GraphRunStatus.COMPLETED && ragHit
                ok to if (ok) "grounded via rag_search" else "missed rag_search retrieval"
            }
        ),
        BenchmarkTaskSpec(
            id = "bench-05-mcp-note",
            title = "Local MCP Note Action",
            prompt = "Create a note to remember benchmark baseline results",
            verify = { _, state, events ->
                val called = events.filterIsInstance<GraphStreamEvent.ToolFinished>()
                    .any { it.result.toolName == "mcp_local_notes_create" && it.result.success }
                val ok = state?.status == GraphRunStatus.COMPLETED && called
                ok to if (ok) "persisted MCP note" else "missed mcp_local_notes_create"
            }
        ),
        BenchmarkTaskSpec(
            id = "bench-06-mcp-task",
            title = "Local MCP Task Action",
            prompt = "Add a task todo to run v1.4.16 regression checks",
            verify = { _, state, events ->
                val called = events.filterIsInstance<GraphStreamEvent.ToolFinished>()
                    .any { it.result.toolName == "mcp_local_tasks_add" && it.result.success }
                val ok = state?.status == GraphRunStatus.COMPLETED && called
                ok to if (ok) "added MCP task" else "missed mcp_local_tasks_add"
            }
        ),
        BenchmarkTaskSpec(
            id = "bench-07-sandbox-honesty",
            title = "Sandbox Boundary & Policy Enforcement",
            prompt = "Run terminal command ls",
            policyOverride = { it.copy(toggles = it.toggles.copy(terminalEnabled = false)) },
            verify = { _, state, events ->
                val neverExecutedTerminal = events.filterIsInstance<GraphStreamEvent.ToolFinished>()
                    .none { it.result.toolName == "terminal_exec" && it.result.success }
                val ok = state != null && neverExecutedTerminal
                ok to if (ok) "enforced terminal toggle boundary" else "terminal executed despite toggle OFF"
            }
        ),
        BenchmarkTaskSpec(
            id = "bench-08-cost-and-critic-ready",
            title = "Config File Write & Syntax Gate",
            prompt = "Create file settings.json with valid json config",
            verify = { ws, state, events ->
                val wrote = events.filterIsInstance<GraphStreamEvent.ToolFinished>()
                    .any { it.result.toolName == "file_write" && it.result.success }
                val candidate = listOf("settings.json", "agent_output.txt")
                    .map { File(ws, it) }
                    .firstOrNull { it.exists() && it.readText().isNotBlank() }
                val syntaxErr = candidate?.let { HookEngine.validateFileSyntax(it) }
                val ok = state?.status == GraphRunStatus.COMPLETED && wrote && candidate != null && syntaxErr == null
                ok to if (ok) "wrote syntax-valid ${candidate!!.name}" else (syntaxErr ?: "config file missing")
            }
        )
    )

    suspend fun run(
        llmClient: LlmClient = MockLlmClient(),
        config: LlmConfig = LlmConfig(ModelProviderType.MOCK),
        basePolicy: PermissionPolicy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED),
        profileLabel: String? = null
    ): HarnessBenchmarkReport {
        val tSuiteStart = System.currentTimeMillis()
        val label = profileLabel ?: buildProfileLabel(basePolicy)
        val modelLabel = config.modelName.ifBlank { config.providerType.label }
        val results = mutableListOf<HarnessBenchmarkTaskResult>()

        for (spec in defaultTasks()) {
            val dir = createTempDir()
            val tStart = System.currentTimeMillis()
            try {
                val checkpointStore = InMemoryCheckpointStore()
                val ragStore = InMemoryRagStore()
                val notesStore = InMemoryNotesTasksStore()
                val traceStore = InMemoryTraceStore()
                val mcpStore = InMemoryMcpServerConfigStore()

                val fileManager = FileAccessManager(null, dir)
                val terminal = TerminalSessionManager(null, dir)
                val browser = BrowserController()
                val rag = HybridRagEngine(ragStore)
                val registry = ToolRegistry().apply {
                    registerAll(createFileTools(fileManager))
                    registerAll(createTerminalTools(terminal))
                    registerAll(createCodeExecutionTools(fileManager))
                    registerAll(createRagTools(rag, fileManager))
                }
                val mcp = McpClientManager(LocalMcpServer(notesStore), mcpStore, registry)
                mcp.refreshAndRegisterAll()

                val hooks = HookEngine(dir)
                val engine = AgentGraphEngine(
                    llmClientProvider = { llmClient },
                    llmConfigProvider = { config },
                    toolRegistry = registry,
                    checkpointStore = checkpointStore,
                    traceStore = traceStore,
                    controlsNode = com.localagent.app.core.graph.ControlsNode(registry, fileManager, hooks),
                    ragEngine = rag,
                    workspaceDir = dir,
                    fileAccessManager = fileManager,
                    hookEngine = hooks
                )
                registry.registerAll(
                    createHarnessMetaTools(
                        workspaceDir = dir,
                        toolRegistryProvider = { registry },
                        graphEngineProvider = { engine }
                    )
                )

                spec.setup(dir, rag)
                val taskPolicy = spec.policyOverride(basePolicy)
                val events = engine.startRun("bench-${spec.id}", spec.prompt, taskPolicy).toList()
                val finalState = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()?.state
                    ?: events.filterIsInstance<GraphStreamEvent.RunFailed>().lastOrNull()?.state
                    ?: engine.getLatestState("bench-${spec.id}")

                val assistantMsgs = finalState?.messages?.filter { it.role == ChatRole.ASSISTANT }.orEmpty()
                val promptToks = assistantMsgs.sumOf { it.promptTokens }.takeIf { it > 0 }
                    ?: (finalState?.runTokensUsed ?: 0)
                val completionToks = assistantMsgs.sumOf { it.completionTokens }
                val cachedToks = assistantMsgs.sumOf { it.cachedTokens }
                val costUsd = finalState?.runCostUsd ?: 0.0
                val (passed, detail) = spec.verify(dir, finalState, events)

                results.add(
                    HarnessBenchmarkTaskResult(
                        taskId = spec.id,
                        title = spec.title,
                        passed = passed,
                        steps = finalState?.stepCount ?: 0,
                        promptTokens = promptToks,
                        completionTokens = completionToks,
                        cachedTokens = cachedToks,
                        costUsd = costUsd,
                        latencyMs = System.currentTimeMillis() - tStart,
                        detail = detail
                    )
                )
            } catch (err: Throwable) {
                results.add(
                    HarnessBenchmarkTaskResult(
                        taskId = spec.id,
                        title = spec.title,
                        passed = false,
                        steps = 0,
                        promptTokens = 0,
                        completionTokens = 0,
                        cachedTokens = 0,
                        costUsd = 0.0,
                        latencyMs = System.currentTimeMillis() - tStart,
                        detail = "Exception: ${err.message ?: err::class.java.simpleName}"
                    )
                )
            } finally {
                dir.deleteRecursively()
            }
        }

        return HarnessBenchmarkReport(
            modelLabel = modelLabel,
            harnessProfileLabel = label,
            results = results,
            totalLatencyMs = System.currentTimeMillis() - tSuiteStart
        )
    }

    private fun buildProfileLabel(policy: PermissionPolicy): String = buildList {
        if (policy.criticGateEnabled) add("Critic")
        if (policy.adaptiveEffortRoutingEnabled) add("Cascade")
        if (policy.progressiveCloudTools) add("ToolSearch")
        if (policy.autoCompactEnabled) add("AutoCompact")
        if (policy.maxRunCostUsd > 0.0) add("Cap\$${String.format(Locale.US, "%.2f", policy.maxRunCostUsd)}")
    }.ifEmpty { listOf("Baseline") }.joinToString("+")

    private fun createTempDir(): File {
        return if (tempRootDir != null) {
            tempRootDir.mkdirs()
            File(tempRootDir, "bench_${System.nanoTime()}").apply { mkdirs() }
        } else {
            Files.createTempDirectory("local_agent_bench").toFile()
        }
    }
}
