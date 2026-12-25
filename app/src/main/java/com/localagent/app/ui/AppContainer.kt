package com.localagent.app.ui

import android.content.Context
import com.localagent.app.core.evals.EvalSuite
import com.localagent.app.core.evals.TracingRecorder
import com.localagent.app.core.github.AppUpdater
import com.localagent.app.core.github.GitHubClient
import com.localagent.app.core.github.createGitHubTools
import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.llm.*
import com.localagent.app.core.mcp.LocalMcpServer
import com.localagent.app.core.mcp.McpClientManager
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.storage.*
import com.localagent.app.core.tools.*
import java.io.File

/**
 * Clean manual DI container wiring all 10 roadmap layers without code-generation overhead.
 */
class AppContainer(val context: Context) {
    private val dbHelper = LocalAgentDbHelper(context)
    private val githubPrefs = context.getSharedPreferences("local_agent_github", Context.MODE_PRIVATE)
    val workspaceDir = File(context.filesDir, "workspace").apply { mkdirs() }
    val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
    val tracesDir = File(context.filesDir, "traces").apply { mkdirs() }

    val checkpointStore: CheckpointStore = SqliteCheckpointStore(dbHelper)
    val ragStore: RagStore = SqliteRagStore(dbHelper)
    val notesTasksStore: NotesTasksStore = SqliteNotesTasksStore(dbHelper)
    val traceStore: TraceStore = SqliteTraceStore(dbHelper)
    val modelRegistryStore: ModelRegistryStore = SqliteModelRegistryStore(dbHelper)
    val mcpServerConfigStore: McpServerConfigStore = SqliteMcpServerConfigStore(dbHelper)

    val fileAccessManager = FileAccessManager(context, workspaceDir)
    val terminalManager = TerminalSessionManager(context, workspaceDir)
    val browserController = BrowserController()
    val ragEngine = HybridRagEngine(ragStore)
    val modelHub = ModelHubRepository(
        context = context,
        modelsDir = modelsDir,
        registry = modelRegistryStore,
        hfTokenProvider = { getHfToken() }
    )

    fun getHfToken(): String? =
        githubPrefs.getString("hf_token", null)?.takeIf { it.isNotBlank() }

    fun saveHfToken(token: String) {
        if (token.isNotBlank()) githubPrefs.edit().putString("hf_token", token.trim()).apply()
    }

    fun clearHfToken() {
        githubPrefs.edit().remove("hf_token").apply()
    }

    fun getThemePreference(): com.localagent.app.ui.theme.ThemePreference {
        val raw = githubPrefs.getString("theme_pref", null) ?: return com.localagent.app.ui.theme.ThemePreference.SYSTEM
        return runCatching { com.localagent.app.ui.theme.ThemePreference.valueOf(raw) }
            .getOrDefault(com.localagent.app.ui.theme.ThemePreference.SYSTEM)
    }

    fun saveThemePreference(pref: com.localagent.app.ui.theme.ThemePreference) {
        githubPrefs.edit().putString("theme_pref", pref.name).apply()
    }

    fun getGitHubDefaultRepo(): String =
        githubPrefs.getString("default_repo", AppUpdater.DEFAULT_REPO)?.takeIf { it.isNotBlank() } ?: AppUpdater.DEFAULT_REPO

    fun getGitHubPat(): String? =
        githubPrefs.getString("pat", null)?.takeIf { it.isNotBlank() }

    fun saveGitHubConfig(defaultRepo: String, pat: String?) {
        val editor = githubPrefs.edit()
        editor.putString("default_repo", defaultRepo.trim().ifBlank { AppUpdater.DEFAULT_REPO })
        if (pat != null && pat.isNotBlank()) editor.putString("pat", pat.trim())
        editor.apply()
    }

    fun clearGitHubPat() {
        githubPrefs.edit().remove("pat").apply()
    }

    val githubClient = GitHubClient(tokenProvider = { getGitHubPat() })
    val appUpdater = AppUpdater(githubClient)

    val toolRegistry = ToolRegistry().apply {
        registerAll(createFileTools(fileAccessManager))
        registerAll(createTerminalTools(terminalManager))
        registerAll(createBrowserTools(browserController))
        registerAll(createRagTools(ragEngine, fileAccessManager))
        registerAll(createGitHubTools(githubClient) { getGitHubDefaultRepo() })
        registerAll(createAndroidOperatorTools(context, fileAccessManager))
    }

    val localMcpServer = LocalMcpServer(notesTasksStore)
    val mcpClientManager = McpClientManager(localMcpServer, mcpServerConfigStore, toolRegistry)

    val llamaCppClient = LlamaCppClient()
    val openAiCompatibleClient = OpenAiCompatibleClient()
    val mockLlmClient = MockLlmClient()

    val cpuTopology: CpuTopology = DevicePerfTuner.detectAndroidCpuTopology()

    @Volatile
    var currentLlmConfig: LlmConfig = LlmConfig(
        providerType = ModelProviderType.MOCK,
        modelName = "mock-offline-agent",
        maxTokens = PerformancePreset.BALANCED.maxTokens,
        contextLength = PerformancePreset.BALANCED.contextLength,
        threads = cpuTopology.recommendedDecodeThreads,
        prefillThreads = cpuTopology.recommendedPrefillThreads,
        performancePreset = PerformancePreset.BALANCED
    )

    fun activeLlmClient(): LlmClient {
        val raw = when (currentLlmConfig.providerType) {
            ModelProviderType.LOCAL_GGUF -> llamaCppClient
            ModelProviderType.OPENAI_COMPATIBLE -> openAiCompatibleClient
            ModelProviderType.MOCK -> mockLlmClient
        }
        return RetryingLlmClient(raw, maxRetries = 2)
    }

    val controlsNode = ControlsNode(toolRegistry, fileAccessManager)
    val graphEngine: AgentGraphEngine = AgentGraphEngine(
        llmClientProvider = { activeLlmClient() },
        llmConfigProvider = { currentLlmConfig },
        toolRegistry = toolRegistry,
        checkpointStore = checkpointStore,
        traceStore = traceStore,
        controlsNode = controlsNode,
        ragEngine = ragEngine,
        workspaceDir = workspaceDir
    )
    val multiAgentCoordinator = com.localagent.app.core.multiagent.MultiAgentCoordinator(
        graphEngine = graphEngine,
        traceStore = traceStore,
        llmConfigProvider = { currentLlmConfig }
    )
    val tracingRecorder = TracingRecorder(traceStore)
    val evalSuite = EvalSuite(context.cacheDir)

    init {
        toolRegistry.registerAll(createHarnessMetaTools(workspaceDir) { graphEngine })
        seedInitialWorkspaceIfEmpty()
    }

    private fun seedInitialWorkspaceIfEmpty() {
        val readme = File(workspaceDir, "welcome.md")
        if (!readme.exists()) {
            readme.writeText(
                """
                # Welcome to AI Assistant Local

                This is your sandboxed on-device agent workspace.
                - Use **Files & RAG** to grant Android SAF folders or toggle All Files Access.
                - Use **Terminal** for built-in utilities (`ls`, `tree`, `grep`, `find`, `calc`, `zip`) and shell commands.
                - Use **Browser** to let the agent inspect live web pages and ingest them to RAG.
                - Use **Models** to search Hugging Face and download any `.gguf` model (Gemma, Qwen, Llama, Phi, Mistral) for 100% offline inference.
                - Use the **Permission Strip** inside the chatbox to switch between **Sandboxed**, **Balanced**, and **Unrestricted**.
                """.trimIndent(),
                Charsets.UTF_8
            )
            runCatching {
                ragEngine.ingestText(
                    title = "Welcome Guide",
                    content = readme.readText(),
                    sourceUri = "workspace://welcome.md",
                    docId = "seed-welcome"
                )
            }
        }
    }
}
