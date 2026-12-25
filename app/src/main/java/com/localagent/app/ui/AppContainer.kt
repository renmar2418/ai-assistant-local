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
import com.localagent.app.core.skills.SkillEngine
import com.localagent.app.core.storage.*
import com.localagent.app.core.tools.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Clean manual DI container wiring all 10 roadmap layers + Dual-Tier Harness + Free Cloud Hub.
 */
class AppContainer(val context: Context) {
    private val dbHelper = LocalAgentDbHelper(context)
    private val githubPrefs = context.getSharedPreferences("local_agent_github", Context.MODE_PRIVATE)
    private val llmPrefs = context.getSharedPreferences("local_agent_llm_prefs", Context.MODE_PRIVATE)
    private val prefsJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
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
    val skillEngine = SkillEngine(workspaceDir)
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
        registerAll(createWebResearchTools(browserController, ragEngine))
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
    var onFailoverNotice: ((String) -> Unit)? = null

    @Volatile
    var currentLlmConfig: LlmConfig = loadPersistedLlmConfig()

    fun loadPersistedLlmConfig(): LlmConfig {
        val raw = llmPrefs.getString("active_llm_config", null)
        if (!raw.isNullOrBlank()) {
            runCatching { prefsJson.decodeFromString<LlmConfig>(raw) }.getOrNull()?.let { saved ->
                return saved
            }
        }
        return LlmConfig(
            providerType = ModelProviderType.MOCK,
            modelName = "mock-offline-agent",
            maxTokens = PerformancePreset.BALANCED.maxTokens,
            contextLength = PerformancePreset.BALANCED.contextLength,
            threads = cpuTopology.recommendedDecodeThreads,
            prefillThreads = cpuTopology.recommendedPrefillThreads,
            performancePreset = PerformancePreset.BALANCED
        )
    }

    fun persistLlmConfig(config: LlmConfig) {
        currentLlmConfig = config
        runCatching {
            llmPrefs.edit().putString("active_llm_config", prefsJson.encodeToString(config)).apply()
        }
    }

    fun listSavedCloudProfiles(): List<SavedCloudProfile> {
        val raw = llmPrefs.getString("cloud_profiles", null)
        val savedMap = if (!raw.isNullOrBlank()) {
            runCatching { prefsJson.decodeFromString<List<SavedCloudProfile>>(raw) }
                .getOrDefault(emptyList())
                .associateBy { it.presetId }
        } else emptyMap()

        val githubPat = getGitHubPat().orEmpty()
        return CloudProviderCatalog.presets.map { preset ->
            val existing = savedMap[preset.id]
            if (existing != null) {
                if (preset.id == "github" && existing.apiKey.isBlank() && githubPat.isNotBlank()) {
                    existing.copy(apiKey = githubPat)
                } else existing
            } else {
                val defaultKey = if (preset.id == "github") githubPat else ""
                CloudProviderCatalog.defaultProfileFor(preset, fallbackApiKey = defaultKey)
            }
        }
    }

    fun saveCloudProfile(profile: SavedCloudProfile) {
        val updated = listSavedCloudProfiles().map {
            if (it.presetId == profile.presetId) profile else it
        }
        runCatching {
            llmPrefs.edit().putString("cloud_profiles", prefsJson.encodeToString(updated)).apply()
        }
    }

    fun buildFailoverCandidates(activeConfig: LlmConfig): List<FailoverCandidate> {
        val list = mutableListOf<FailoverCandidate>()

        // 1) Same-Key Smart Model Fallback FIRST (e.g. dead Nvidia :free 404 -> openrouter/free on same key!)
        val activePreset = CloudProviderCatalog.byId(activeConfig.activeCloudPresetId)
            ?: CloudProviderCatalog.detectFromApiKey(activeConfig.apiKey)
        if (activePreset != null && activeConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE && activeConfig.apiKey.isNotBlank()) {
            for (fallbackModel in activePreset.fallbackModels) {
                if (fallbackModel.equals(activeConfig.modelName, ignoreCase = true)) continue
                list.add(
                    FailoverCandidate(
                        id = "${activePreset.id}_fallback_$fallbackModel",
                        label = "${activePreset.shortName} ($fallbackModel)",
                        client = openAiCompatibleClient,
                        config = activeConfig.copy(
                            baseUrl = activePreset.baseUrl,
                            modelName = fallbackModel,
                            activeCloudPresetId = activePreset.id
                        )
                    )
                )
            }
        }

        // 2) Cross-Provider Failover across all other ready saved cloud profiles
        for (profile in listSavedCloudProfiles()) {
            val preset = CloudProviderCatalog.byId(profile.presetId)
            val requiresKey = preset?.requiresApiKey ?: true
            if (!profile.enabledForFailover || !profile.isReady(requiresKey)) continue
            if (profile.presetId == "custom" && profile.baseUrl.contains("127.0.0.1")) continue
            list.add(
                FailoverCandidate(
                    id = profile.presetId,
                    label = "${preset?.shortName ?: profile.displayName} (${profile.modelName})",
                    client = openAiCompatibleClient,
                    config = activeConfig.copy(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = profile.baseUrl,
                        apiKey = profile.apiKey,
                        modelName = profile.modelName,
                        contextLength = profile.contextLength,
                        maxTokens = profile.maxTokens,
                        activeCloudPresetId = profile.presetId
                    )
                )
            )
        }

        // 3) Offline Local GGUF Fallback when phone has no network
        if (activeConfig.offlineLocalFallbackEnabled && LlamaCppBridge.isModelLoaded()) {
            val localName = LlamaCppBridge.loadedPath().substringAfterLast('/').ifBlank { "Local GGUF" }
            list.add(
                FailoverCandidate(
                    id = "local_gguf",
                    label = "Offline GGUF ($localName)",
                    client = llamaCppClient,
                    config = activeConfig.copy(
                        providerType = ModelProviderType.LOCAL_GGUF,
                        modelName = localName,
                        contextLength = activeConfig.performancePreset.contextLength,
                        maxTokens = activeConfig.performancePreset.maxTokens
                    )
                )
            )
        }
        return list
    }

    // --- Thread Metadata (Rename / Pin / Delete) ---
    fun listThreadMetadata(): Map<String, com.localagent.app.core.model.ThreadMetadata> {
        val raw = llmPrefs.getString("thread_metadata", null) ?: return emptyMap()
        return runCatching {
            prefsJson.decodeFromString<List<com.localagent.app.core.model.ThreadMetadata>>(raw)
                .associateBy { it.threadId }
        }.getOrDefault(emptyMap())
    }

    private fun saveThreadMetadataMap(map: Map<String, com.localagent.app.core.model.ThreadMetadata>) {
        runCatching {
            llmPrefs.edit().putString("thread_metadata", prefsJson.encodeToString(map.values.toList())).apply()
        }
    }

    fun renameThread(threadId: String, newTitle: String) {
        val map = listThreadMetadata().toMutableMap()
        val cur = map[threadId] ?: com.localagent.app.core.model.ThreadMetadata(threadId)
        map[threadId] = cur.copy(customTitle = newTitle.trim())
        saveThreadMetadataMap(map)
    }

    fun togglePinThread(threadId: String) {
        val map = listThreadMetadata().toMutableMap()
        val cur = map[threadId] ?: com.localagent.app.core.model.ThreadMetadata(threadId)
        map[threadId] = cur.copy(pinned = !cur.pinned)
        saveThreadMetadataMap(map)
    }

    fun deleteThreadMetadata(threadId: String) {
        val map = listThreadMetadata().toMutableMap()
        if (map.remove(threadId) != null) {
            saveThreadMetadataMap(map)
        }
    }

    fun activeLlmClient(): LlmClient {
        val cfg = currentLlmConfig
        return when (cfg.providerType) {
            ModelProviderType.LOCAL_GGUF -> RetryingLlmClient(llamaCppClient, maxRetries = 1)
            ModelProviderType.OPENAI_COMPATIBLE -> FailoverLlmClient(
                primaryClient = openAiCompatibleClient,
                fallbackCandidatesProvider = { buildFailoverCandidates(currentLlmConfig) },
                autoFailoverEnabled = { currentLlmConfig.autoFailoverEnabled },
                onFailoverNotice = { msg -> onFailoverNotice?.invoke(msg) }
            )
            ModelProviderType.MOCK -> RetryingLlmClient(mockLlmClient, maxRetries = 1)
        }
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
        workspaceDir = workspaceDir,
        fileAccessManager = fileAccessManager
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
