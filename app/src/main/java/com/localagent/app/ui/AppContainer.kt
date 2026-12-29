package com.localagent.app.ui

import android.content.Context
import com.localagent.app.core.bridges.ShizukuShellBridge
import com.localagent.app.core.bridges.UsbOtgBridgeServer
import com.localagent.app.core.bridges.createShizukuTools
import com.localagent.app.core.bridges.createUsbOtgTools
import com.localagent.app.core.evals.EvalSuite
import com.localagent.app.core.evals.TracingRecorder
import com.localagent.app.core.github.AppUpdater
import com.localagent.app.core.github.GitHubClient
import com.localagent.app.core.github.createGitHubTools
import com.localagent.app.core.github.createLocalGitTools
import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.guardrails.HookEngine
import com.localagent.app.core.llm.*
import com.localagent.app.core.marketplace.PluginMarketplaceRepository
import com.localagent.app.core.mcp.LocalMcpServer
import com.localagent.app.core.mcp.McpClientManager
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.LocalModelInfo
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.model.StudioUxPreferences
import com.localagent.app.core.model.ThreadMetadata
import com.localagent.app.core.model.withoutSecrets
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.skills.CustomAgentRegistry
import com.localagent.app.core.skills.PersonaEngine
import com.localagent.app.core.skills.SkillEngine
import com.localagent.app.core.storage.*
import com.localagent.app.core.tools.*
import com.localagent.app.ui.theme.ThemePreference
import java.io.File

/**
 * Clean manual DI container (slimmed in Wave 2 v1.4.7 via ProfileSettingsRepository):
 * Wires all 10 roadmap layers + Dual-Tier Harness + 14-Provider Multi-Key Cloud Hub +
 * Role Routing + Studio Personas + Custom Subagents & Lifecycle Hooks.
 */
class AppContainer(val context: Context) {
    private val dbHelper = LocalAgentDbHelper.getInstance(context)
    val secretStore = SecureSecretStore(context)
    private val githubPrefs = context.getSharedPreferences("local_agent_github", Context.MODE_PRIVATE)
    private val llmPrefs = context.getSharedPreferences("local_agent_llm_prefs", Context.MODE_PRIVATE)
    val workspaceDir = File(context.filesDir, "workspace").apply { mkdirs() }
    val attachmentsDir = File(workspaceDir, ".harness/attachments").apply { mkdirs() }
    val scratchDir = File(workspaceDir, ".harness/scratch").apply { mkdirs() }
    val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
    val tracesDir = File(context.filesDir, "traces").apply { mkdirs() }
    val dbFile: File
        get() = context.getDatabasePath(dbHelper.databaseName ?: "local_agent.db")

    val checkpointStore: CheckpointStore = SqliteCheckpointStore(dbHelper)
    val ragStore: RagStore = SqliteRagStore(dbHelper)
    val notesTasksStore: NotesTasksStore = SqliteNotesTasksStore(dbHelper)
    val traceStore: TraceStore = SqliteTraceStore(dbHelper)
    val modelRegistryStore: ModelRegistryStore = SqliteModelRegistryStore(dbHelper)
    val mcpServerConfigStore: McpServerConfigStore = SqliteMcpServerConfigStore(
        dbHelper = dbHelper,
        secretCodec = secretStore::encryptText,
        secretDecoder = secretStore::decryptText
    )

    val fileAccessManager = FileAccessManager(context, workspaceDir)
    val terminalManager = TerminalSessionManager(context, workspaceDir)
    val shizukuBridge = ShizukuShellBridge(context, workspaceDir)
    val usbOtgBridge = UsbOtgBridgeServer(context)
    val marketplaceRepository = PluginMarketplaceRepository(workspaceDir, mcpServerConfigStore)
    val browserController = BrowserController()
    val ragEngine = HybridRagEngine(ragStore)
    val skillEngine = SkillEngine(workspaceDir)
    val personaEngine = PersonaEngine(workspaceDir)
    val customAgentRegistry = CustomAgentRegistry(workspaceDir)
    val hookEngine = HookEngine(workspaceDir)
    val providerHealthTracker = ProviderHealthTracker()

    val llamaCppClient = LlamaCppClient()
    val openAiCompatibleClient = OpenAiCompatibleClient()
    val mockLlmClient = MockLlmClient()
    val cpuTopology: CpuTopology = DevicePerfTuner.detectAndroidCpuTopology()

    val profileSettings = ProfileSettingsRepository(
        githubPrefs = githubPrefs,
        llmPrefs = llmPrefs,
        secretStore = secretStore,
        modelRegistryStore = modelRegistryStore,
        openAiCompatibleClient = openAiCompatibleClient,
        llamaCppClient = llamaCppClient,
        cpuTopology = cpuTopology
    )

    @Volatile
    var onFailoverNotice: ((String) -> Unit)? = null

    @Volatile
    var currentLlmConfig: LlmConfig = profileSettings.loadPersistedLlmConfig()

    val modelHub = ModelHubRepository(
        context = context,
        modelsDir = modelsDir,
        registry = modelRegistryStore,
        hfTokenProvider = { getHfToken() }
    )

    // --- Delegated Settings, Profiles, Routing, Metadata & Bookmarks ---
    fun getHfToken(): String? = profileSettings.getHfToken()
    fun saveHfToken(token: String) = profileSettings.saveHfToken(token)
    fun clearHfToken() = profileSettings.clearHfToken()

    fun getThemePreference(): ThemePreference = profileSettings.getThemePreference()
    fun saveThemePreference(pref: ThemePreference) = profileSettings.saveThemePreference(pref)

    fun loadStudioUxPreferences(): StudioUxPreferences = profileSettings.loadStudioUxPreferences()
    fun saveStudioUxPreferences(prefs: StudioUxPreferences) = profileSettings.saveStudioUxPreferences(prefs)

    fun loadPermissionPolicy(): com.localagent.app.core.model.PermissionPolicy = profileSettings.loadPermissionPolicy()
    fun savePermissionPolicy(policy: com.localagent.app.core.model.PermissionPolicy) = profileSettings.savePermissionPolicy(policy)

    fun getActivePersonaId(): String = profileSettings.getActivePersonaId()
    fun saveActivePersonaId(personaId: String) = profileSettings.saveActivePersonaId(personaId)

    fun getGitHubDefaultRepo(): String = profileSettings.getGitHubDefaultRepo()
    fun getGitHubPat(): String? = profileSettings.getGitHubPat()
    fun saveGitHubConfig(defaultRepo: String, pat: String?) = profileSettings.saveGitHubConfig(defaultRepo, pat)
    fun clearGitHubPat() = profileSettings.clearGitHubPat()

    fun isHardwareKeystoreActive(): Boolean = secretStore.isHardwareKeystoreActive()

    fun computeSnapshotsDiskBytes(): Long {
        val dir = File(workspaceDir, ".harness/snapshots")
        if (!dir.exists()) return 0L
        return runCatching { dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)
    }

    fun resetAllSecrets() {
        secretStore.resetAllSecrets()
        githubPrefs.edit().remove("pat").remove("hf_token").apply()
        val strippedProfiles = profileSettings.listSavedCloudProfiles().map { it.copy(apiKey = "") }
        profileSettings.persistCloudProfilesList(strippedProfiles)
        val cleanedCfg = currentLlmConfig.withoutSecrets()
        currentLlmConfig = cleanedCfg
        profileSettings.persistLlmConfig(cleanedCfg)
        runCatching {
            for (srv in mcpServerConfigStore.listServers()) {
                mcpServerConfigStore.upsertServer(srv.copy(authHeader = ""))
            }
        }
    }

    fun loadPersistedLlmConfig(): LlmConfig = profileSettings.loadPersistedLlmConfig()

    fun persistLlmConfig(config: LlmConfig) {
        currentLlmConfig = config
        profileSettings.persistLlmConfig(config)
    }

    fun hydrateLlmConfigSecrets(config: LlmConfig): LlmConfig = profileSettings.hydrateLlmConfigSecrets(config)
    fun loadRoleRoutingConfig(): ModelRoleRoutingConfig = profileSettings.loadRoleRoutingConfig()
    fun saveRoleRoutingConfig(config: ModelRoleRoutingConfig) = profileSettings.saveRoleRoutingConfig(config)
    fun listSavedCloudProfiles(): List<SavedCloudProfile> = profileSettings.listSavedCloudProfiles()
    fun saveCloudProfile(profile: SavedCloudProfile) = profileSettings.saveCloudProfile(profile)
    fun connectApiKeyProfile(rawKey: String, overridePresetId: String? = null, customLabel: String? = null): SavedCloudProfile? =
        profileSettings.connectApiKeyProfile(rawKey, overridePresetId, customLabel)
    fun togglePinnedCloudModel(profileId: String, modelId: String): SavedCloudProfile? =
        profileSettings.togglePinnedCloudModel(profileId, modelId)
    fun deleteCloudProfile(profileId: String) = profileSettings.deleteCloudProfile(profileId)

    fun listSelectableModelTargets(
        installedModels: List<LocalModelInfo> = modelRegistryStore.listModels(),
        loadedGgufPath: String = LlamaCppBridge.loadedPath(),
        activeConfig: LlmConfig = currentLlmConfig,
        preloadedCloudProfiles: List<SavedCloudProfile>? = null
    ): List<SelectableModelTarget> = profileSettings.listSelectableModelTargets(
        installedModels = installedModels,
        loadedGgufPath = loadedGgufPath,
        activeConfig = activeConfig,
        preloadedCloudProfiles = preloadedCloudProfiles
    )

    fun resolveConfigForTarget(target: SelectableModelTarget, baseConfig: LlmConfig = currentLlmConfig): LlmConfig =
        profileSettings.resolveConfigForTarget(target, baseConfig)

    fun resolveRoleConfig(
        isPlanningTurn: Boolean = false,
        isSubagent: Boolean = false,
        modelHint: String? = null,
        baseConfig: LlmConfig = currentLlmConfig
    ): LlmConfig? = profileSettings.resolveRoleConfig(isPlanningTurn, isSubagent, modelHint, baseConfig)

    fun buildFailoverCandidates(activeConfig: LlmConfig): List<FailoverCandidate> =
        profileSettings.buildFailoverCandidates(activeConfig)

    fun listThreadMetadata(): Map<String, ThreadMetadata> = profileSettings.listThreadMetadata()
    fun renameThread(threadId: String, newTitle: String) = profileSettings.renameThread(threadId, newTitle)
    fun togglePinThread(threadId: String) = profileSettings.togglePinThread(threadId)
    fun toggleArchiveThread(threadId: String): Boolean = profileSettings.toggleArchiveThread(threadId)
    fun setThreadProject(threadId: String, projectId: String?, createdAtMs: Long? = null) =
        profileSettings.setThreadProject(threadId, projectId, createdAtMs)
    fun ensureThreadCreatedAt(threadId: String, fallbackMs: Long = System.currentTimeMillis()) =
        profileSettings.ensureThreadCreatedAt(threadId, fallbackMs)
    fun deleteThreadMetadata(threadId: String) = profileSettings.deleteThreadMetadata(threadId)

    fun listProjects(): List<com.localagent.app.core.model.ProjectFolder> = profileSettings.listProjects()
    fun upsertProject(project: com.localagent.app.core.model.ProjectFolder) = profileSettings.upsertProject(project)
    fun renameProject(projectId: String, newName: String) = profileSettings.renameProject(projectId, newName)
    fun deleteProject(projectId: String) = profileSettings.deleteProject(projectId)

    fun listBookmarks(): List<BookmarkedMessage> = profileSettings.listBookmarks()
    fun toggleBookmark(threadId: String, message: ChatMessage): List<BookmarkedMessage> =
        profileSettings.toggleBookmark(threadId, message)

    val githubClient = GitHubClient(tokenProvider = { getGitHubPat() })
    val appUpdater = AppUpdater(githubClient)

    val toolRegistry = ToolRegistry().apply {
        registerAll(createFileTools(fileAccessManager))
        registerAll(createTerminalTools(terminalManager))
        registerAll(createCodeExecutionTools(fileAccessManager))
        registerAll(createWebResearchTools(browserController, ragEngine))
        registerAll(createBrowserTools(browserController, scratchDir))
        registerAll(createRagTools(ragEngine, fileAccessManager))
        registerAll(createGitHubTools(githubClient) { getGitHubDefaultRepo() })
        registerAll(createLocalGitTools(workspaceDir))
        registerAll(createAndroidOperatorTools(context, fileAccessManager))
        registerAll(createShizukuTools(shizukuBridge))
        registerAll(createUsbOtgTools(usbOtgBridge))
    }

    val contextPinResolver = ContextPinResolver(
        workspaceDir = workspaceDir,
        fileAccessManager = fileAccessManager,
        terminalManager = terminalManager,
        browserController = browserController,
        ragEngine = ragEngine,
        toolRegistry = toolRegistry
    )

    val localMcpServer = LocalMcpServer(notesTasksStore)
    val mcpClientManager = McpClientManager(localMcpServer, mcpServerConfigStore, toolRegistry)

    fun clientForConfig(cfg: LlmConfig, allowFailover: Boolean = true): LlmClient {
        return when (cfg.providerType) {
            ModelProviderType.LOCAL_GGUF -> RetryingLlmClient(llamaCppClient, maxRetries = 1)
            ModelProviderType.OPENAI_COMPATIBLE -> if (allowFailover) {
                FailoverLlmClient(
                    primaryClient = openAiCompatibleClient,
                    fallbackCandidatesProvider = { buildFailoverCandidates(cfg) },
                    autoFailoverEnabled = { cfg.autoFailoverEnabled },
                    healthTracker = providerHealthTracker,
                    onFailoverNotice = { msg -> onFailoverNotice?.invoke(msg) }
                )
            } else {
                openAiCompatibleClient
            }
            ModelProviderType.MOCK -> RetryingLlmClient(mockLlmClient, maxRetries = 1)
        }
    }

    fun activeLlmClient(): LlmClient = clientForConfig(currentLlmConfig, allowFailover = true)

    val controlsNode = ControlsNode(toolRegistry, fileAccessManager, hookEngine)
    val graphEngine: AgentGraphEngine = AgentGraphEngine(
        llmClientProvider = { activeLlmClient() },
        llmConfigProvider = { currentLlmConfig },
        toolRegistry = toolRegistry,
        checkpointStore = checkpointStore,
        traceStore = traceStore,
        controlsNode = controlsNode,
        ragEngine = ragEngine,
        workspaceDir = workspaceDir,
        fileAccessManager = fileAccessManager,
        hookEngine = hookEngine,
        llmClientForConfigProvider = { cfg -> clientForConfig(cfg, allowFailover = true) },
        secretHydrator = ::hydrateLlmConfigSecrets,
        activePersonaPromptProvider = { personaEngine.findById(getActivePersonaId()).instructions }
    )
    val multiAgentCoordinator = com.localagent.app.core.multiagent.MultiAgentCoordinator(
        graphEngine = graphEngine,
        traceStore = traceStore,
        llmConfigProvider = { currentLlmConfig },
        selectableCloudTargetsProvider = { listSelectableModelTargets() },
        configResolver = { target, base -> resolveConfigForTarget(target, base) },
        llmClientProvider = { activeLlmClient() },
        secretHydrator = ::hydrateLlmConfigSecrets
    )
    val tracingRecorder = TracingRecorder(traceStore)
    val evalSuite = EvalSuite(context.cacheDir)

    init {
        toolRegistry.registerAll(
            createHarnessMetaTools(
                workspaceDir = workspaceDir,
                graphEngineProvider = { graphEngine },
                skillEngine = skillEngine,
                customAgentRegistry = customAgentRegistry,
                subagentConfigResolver = { hint -> resolveRoleConfig(isSubagent = true, modelHint = hint) }
            )
        )
        seedInitialWorkspaceIfEmpty()
    }

    private fun seedInitialWorkspaceIfEmpty() {
        val readme = File(workspaceDir, "welcome.md")
        if (!readme.exists()) {
            readme.writeText(
                """
                # AI Assistant Local Workspace

                This directory is the on-device sandbox workspace for your local agent.
                - Use `@file`, `@folder`, `@browser`, `@terminal`, `@url`, or `@model` inside the chatbox.
                - Stack skills like `/grill-me` + `/plan` directly in Chat, or customize `.harness/skills/`, `.harness/personas/`, `.harness/agents/` (`.claude/agents/`), and `.harness/hooks.json`.
                - Try Multi-API Role Routing (`Plan` vs `Act` vs `Subagent`) inside `[✦ Model ▾]`.
                """.trimIndent()
            )
        }
    }
}
