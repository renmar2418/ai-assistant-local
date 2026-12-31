package com.pocket.app.ui

import android.content.Context
import com.pocket.app.core.bridges.ShizukuShellBridge
import com.pocket.app.core.bridges.UsbOtgBridgeServer
import com.pocket.app.core.bridges.createShizukuTools
import com.pocket.app.core.bridges.createUsbOtgTools
import com.pocket.app.core.evals.EvalSuite
import com.pocket.app.core.evals.TracingRecorder
import com.pocket.app.core.github.AppUpdater
import com.pocket.app.core.github.GitHubClient
import com.pocket.app.core.github.createGitHubTools
import com.pocket.app.core.github.createLocalGitTools
import com.pocket.app.core.graph.AgentGraphEngine
import com.pocket.app.core.graph.ControlsNode
import com.pocket.app.core.guardrails.HookEngine
import com.pocket.app.core.guardrails.WorkspaceTrustManager
import com.pocket.app.core.llm.*
import com.pocket.app.core.marketplace.PluginMarketplaceRepository
import com.pocket.app.core.mcp.LocalMcpServer
import com.pocket.app.core.mcp.McpClientManager
import com.pocket.app.core.multiagent.DynamicWorkflowEngine
import com.pocket.app.core.multiagent.WorktreeSandboxManager
import com.pocket.app.core.multiagent.createDynamicWorkflowTool
import com.pocket.app.core.remote.WorkstationBridgeManager
import com.pocket.app.core.runtime.CustomScheduleManager
import com.pocket.app.core.skills.OutputStyleEngine
import com.pocket.app.core.theme.CustomThemeManager
import com.pocket.app.core.model.ChatMessage
import com.pocket.app.core.model.ModelProviderType
import com.pocket.app.core.model.StudioUxPreferences
import com.pocket.app.core.model.ThreadMetadata
import com.pocket.app.core.model.withoutSecrets
import com.pocket.app.core.rag.HybridRagEngine
import com.pocket.app.core.skills.CustomAgentRegistry
import com.pocket.app.core.skills.PersonaEngine
import com.pocket.app.core.skills.SkillEngine
import com.pocket.app.core.storage.*
import com.pocket.app.core.tools.*
import com.pocket.app.ui.theme.ThemePreference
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
    val pocketPaths = PocketPaths(context.filesDir, workspaceDir).ensureLayout()
    val migrationReceipt: PocketMigrationReceipt = PocketMigrationManager.migrateIfNeeded(pocketPaths)
    val brainDirectoryManager = BrainDirectoryManager(pocketPaths)
    val mediaCasStore = MediaCasStore(pocketPaths)
    val crashLogStore = CrashLogStore(pocketPaths)
    val annotationStore = AnnotationStore(pocketPaths)
    val attachmentsDir = pocketPaths.brainUploadsDir("default")
    val scratchDir = pocketPaths.globalScratchDir
    val tracesDir = pocketPaths.tracesDir
    val dbFile: File
        get() = context.getDatabasePath(dbHelper.databaseName ?: "local_agent.db")

    val checkpointStore: CheckpointStore = SqliteCheckpointStore(dbHelper)
    val ragStore: RagStore = SqliteRagStore(dbHelper)
    val notesTasksStore: NotesTasksStore = SqliteNotesTasksStore(dbHelper)
    val traceStore: TraceStore = SqliteTraceStore(dbHelper)
    val mcpServerConfigStore: McpServerConfigStore = SqliteMcpServerConfigStore(
        dbHelper = dbHelper,
        secretCodec = secretStore::encryptText,
        secretDecoder = secretStore::decryptText
    )

    val fileAccessManager = FileAccessManager(context, workspaceDir, pocketPaths)
    val terminalManager = TerminalSessionManager(context, workspaceDir, pocketPaths)
    val shizukuBridge = ShizukuShellBridge(context, workspaceDir)
    val usbOtgBridge = UsbOtgBridgeServer(context)
    val marketplaceRepository = PluginMarketplaceRepository(workspaceDir, mcpServerConfigStore, pocketPaths)
    val browserController = BrowserController()
    val ragEngine = HybridRagEngine(ragStore)
    val skillEngine = SkillEngine(workspaceDir, pocketPaths)
    val personaEngine = PersonaEngine(workspaceDir, pocketPaths)
    val outputStyleEngine = OutputStyleEngine(workspaceDir, pocketPaths)
    val customAgentRegistry = CustomAgentRegistry(workspaceDir, pocketPaths)
    val hookEngine = HookEngine(workspaceDir, pocketPaths)
    val workspaceTrustManager = WorkspaceTrustManager(workspaceDir, pocketPaths)
    val customThemeManager = CustomThemeManager(workspaceDir, pocketPaths)
    val workstationBridgeManager = WorkstationBridgeManager(workspaceDir, secretStore, pocketPaths = pocketPaths)
    val artifactManager = ArtifactManager(workspaceDir, pocketPaths)
    val worktreeSandboxManager = WorktreeSandboxManager(workspaceDir, pocketPaths)
    val customScheduleManager = CustomScheduleManager(workspaceDir, pocketPaths)
    val providerHealthTracker = ProviderHealthTracker()

    @Volatile
    var onArtifactChanged: ((String, com.pocket.app.core.model.AgentArtifactRecord) -> Unit)? = null

    @Volatile
    var onWorktreeChanged: ((String, com.pocket.app.core.model.SubagentWorktreeRecord) -> Unit)? = null

    @Volatile
    var onScheduleChanged: (() -> Unit)? = null

    @Volatile
    var activeProjectTrustProvider: () -> Boolean = { true }

    @Volatile
    var onCustomThemeActivated: ((com.pocket.app.core.theme.CustomThemePreset) -> Unit)? = null

    val openAiCompatibleClient = OpenAiCompatibleClient()
    val mockLlmClient = MockLlmClient()

    val profileSettings = ProfileSettingsRepository(
        githubPrefs = githubPrefs,
        llmPrefs = llmPrefs,
        secretStore = secretStore,
        openAiCompatibleClient = openAiCompatibleClient
    )

    val persistentWebViewHost: PersistentWebViewHost? = runCatching {
        if (android.os.Looper.getMainLooper() != null) {
            browserController.policyProvider = { loadPermissionPolicy() }
            PersistentWebViewHost(
                appContext = context.applicationContext,
                controller = browserController,
                policyProvider = { browserController.policyProvider() }
            ).also { host ->
                host.setDesktopMode(loadStudioUxPreferences().browserDesktopMode, reloadIfChanged = false)
                browserController.delegate = host
            }
        } else {
            null
        }
    }.getOrNull()

    fun shutdown() {
        usbOtgBridge.stop()
        persistentWebViewHost?.destroy()
    }

    @Volatile
    var onFailoverNotice: ((String) -> Unit)? = null

    @Volatile
    var currentLlmConfig: LlmConfig = profileSettings.loadPersistedLlmConfig()

    // --- Delegated Settings, Profiles, Routing, Metadata & Bookmarks ---
    fun getThemePreference(): ThemePreference = profileSettings.getThemePreference()
    fun saveThemePreference(pref: ThemePreference) {
        profileSettings.saveThemePreference(pref)
        syncPortableConfigJson()
    }

    fun loadStudioUxPreferences(): StudioUxPreferences = profileSettings.loadStudioUxPreferences()
    fun saveStudioUxPreferences(prefs: StudioUxPreferences) {
        profileSettings.saveStudioUxPreferences(prefs)
        syncPortableConfigJson()
    }

    fun loadPermissionPolicy(): com.pocket.app.core.model.PermissionPolicy = profileSettings.loadPermissionPolicy()
    fun savePermissionPolicy(policy: com.pocket.app.core.model.PermissionPolicy) = profileSettings.savePermissionPolicy(policy)

    fun getActivePersonaId(): String = profileSettings.getActivePersonaId()
    fun saveActivePersonaId(personaId: String) {
        profileSettings.saveActivePersonaId(personaId)
        syncPortableConfigJson()
    }

    fun getGitHubDefaultRepo(): String = profileSettings.getGitHubDefaultRepo()
    fun getGitHubPat(): String? = profileSettings.getGitHubPat()
    fun saveGitHubConfig(defaultRepo: String, pat: String?) {
        profileSettings.saveGitHubConfig(defaultRepo, pat)
        syncPortableConfigJson()
    }
    fun clearGitHubPat() = profileSettings.clearGitHubPat()

    fun isHardwareKeystoreActive(): Boolean = secretStore.isHardwareKeystoreActive()

    fun computeSnapshotsDiskBytes(): Long {
        val dirs = listOf(pocketPaths.snapshotsDir, File(workspaceDir, ".harness/snapshots"))
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        return dirs.sumOf { dir ->
            if (!dir.exists()) 0L
            else runCatching { dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)
        }
    }

    /**
     * Syncs portable non-secret global preferences into `.pocket/config/config.json`.
     */
    fun syncPortableConfigJson() {
        runCatching {
            val ux = loadStudioUxPreferences()
            val obj = kotlinx.serialization.json.buildJsonObject {
                put("theme", kotlinx.serialization.json.JsonPrimitive(getThemePreference().name))
                put("activePersonaId", kotlinx.serialization.json.JsonPrimitive(getActivePersonaId()))
                put("activeOutputStyleId", kotlinx.serialization.json.JsonPrimitive(ux.activeOutputStyleId))
                put("activeThemePresetId", kotlinx.serialization.json.JsonPrimitive(ux.activeThemePresetId))
                put("appLanguageTag", kotlinx.serialization.json.JsonPrimitive(ux.appLanguageTag))
                put("browserDesktopMode", kotlinx.serialization.json.JsonPrimitive(ux.browserDesktopMode))
                put("githubDefaultRepo", kotlinx.serialization.json.JsonPrimitive(getGitHubDefaultRepo()))
                put("secretsExcluded", kotlinx.serialization.json.JsonPrimitive(true))
            }
            val pretty = kotlinx.serialization.json.Json { prettyPrint = true }
            pocketPaths.configJsonFile.parentFile?.mkdirs()
            pocketPaths.configJsonFile.writeText(
                pretty.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), obj) + "\n",
                Charsets.UTF_8
            )
        }
    }

    private fun syncProjectFilesToDisk() {
        runCatching {
            val pretty = kotlinx.serialization.json.Json { prettyPrint = true; encodeDefaults = true }
            val projects = profileSettings.listProjects()
            pocketPaths.projectsDir.mkdirs()
            val activeNames = HashSet<String>()
            projects.forEach { proj ->
                val f = pocketPaths.projectFile(proj.id)
                activeNames += f.name
                f.writeText(
                    pretty.encodeToString(com.pocket.app.core.model.ProjectFolder.serializer(), proj) + "\n",
                    Charsets.UTF_8
                )
            }
            pocketPaths.projectsDir.listFiles { f -> f.isFile && f.extension.equals("json", ignoreCase = true) }
                ?.forEach { stale -> if (stale.name !in activeNames) runCatching { stale.delete() } }
        }
    }

    private fun syncBookmarkAnnotationsForThread(threadId: String, bookmarks: List<BookmarkedMessage>) {
        runCatching {
            val threadMarks = bookmarks.filter { it.threadId == threadId }.map { bm ->
                ConversationAnnotation(
                    id = bm.messageId.ifBlank { "${bm.threadId}_${bm.timestampMs}" },
                    threadId = bm.threadId,
                    messageId = bm.messageId,
                    label = "bookmark",
                    note = bm.role,
                    snippet = bm.preview,
                    createdAtMs = bm.timestampMs
                )
            }
            if (threadMarks.isEmpty()) {
                annotationStore.deleteForThread(threadId)
            } else {
                annotationStore.saveForThread(threadId, threadMarks)
            }
        }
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
        activeConfig: LlmConfig = currentLlmConfig,
        preloadedCloudProfiles: List<SavedCloudProfile>? = null
    ): List<SelectableModelTarget> = profileSettings.listSelectableModelTargets(
        activeConfig = activeConfig,
        preloadedCloudProfiles = preloadedCloudProfiles
    )

    fun resolveConfigForTarget(target: SelectableModelTarget, baseConfig: LlmConfig = currentLlmConfig): LlmConfig =
        profileSettings.resolveConfigForTarget(target, baseConfig)

    fun resolveRoleConfig(
        isPlanningTurn: Boolean = false,
        isSubagent: Boolean = false,
        modelHint: String? = null,
        baseConfig: LlmConfig = currentLlmConfig,
        isCritic: Boolean = false
    ): LlmConfig? = profileSettings.resolveRoleConfig(isPlanningTurn, isSubagent, modelHint, baseConfig, isCritic)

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

    fun listProjects(): List<com.pocket.app.core.model.ProjectFolder> = profileSettings.listProjects()
    fun upsertProject(project: com.pocket.app.core.model.ProjectFolder) {
        profileSettings.upsertProject(project)
        syncProjectFilesToDisk()
    }
    fun renameProject(projectId: String, newName: String) {
        profileSettings.renameProject(projectId, newName)
        syncProjectFilesToDisk()
    }
    fun deleteProject(projectId: String) {
        profileSettings.deleteProject(projectId)
        syncProjectFilesToDisk()
    }

    fun listBookmarks(): List<BookmarkedMessage> = profileSettings.listBookmarks()
    fun toggleBookmark(threadId: String, message: ChatMessage): List<BookmarkedMessage> {
        val updated = profileSettings.toggleBookmark(threadId, message)
        syncBookmarkAnnotationsForThread(threadId, updated)
        return updated
    }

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

    val localMcpServer = LocalMcpServer(notesTasksStore)
    val mcpClientManager = McpClientManager(
        localServer = localMcpServer,
        serverConfigStore = mcpServerConfigStore,
        toolRegistry = toolRegistry,
        pocketPaths = pocketPaths
    )

    val contextPinResolver = ContextPinResolver(
        workspaceDir = workspaceDir,
        fileAccessManager = fileAccessManager,
        terminalManager = terminalManager,
        browserController = browserController,
        ragEngine = ragEngine,
        toolRegistry = toolRegistry,
        conversationLookup = { refThreadId ->
            val cp = checkpointStore.getLatestCheckpoint(refThreadId)
            val msgs = cp?.state?.messages?.filter { it.role != com.pocket.app.core.model.ChatRole.SYSTEM }.orEmpty()
            if (msgs.isEmpty()) ""
            else buildString {
                appendLine("Referenced Conversation ($refThreadId):")
                msgs.takeLast(8).forEach { m ->
                    appendLine("[${m.role.name}] ${m.content.take(400)}")
                }
            }
        },
        mcpSummaryLookup = { serverQuery ->
            val q = serverQuery.lowercase()
            val tools = mcpClientManager.discoveredToolInfos().filter {
                q.isBlank() || it.serverId.lowercase().contains(q) || it.serverName.lowercase().contains(q) || it.remoteName.lowercase().contains(q)
            }
            val resources = mcpClientManager.discoveredResources().filter {
                q.isBlank() || it.serverId.lowercase().contains(q) || it.uri.lowercase().contains(q)
            }
            val prompts = mcpClientManager.discoveredPrompts().filter {
                q.isBlank() || it.serverId.lowercase().contains(q) || it.name.lowercase().contains(q)
            }
            buildString {
                if (tools.isNotEmpty()) {
                    appendLine("MCP Tools (${tools.size}):")
                    tools.take(15).forEach { appendLine("- `${it.registeredName}`: ${it.description}") }
                }
                if (resources.isNotEmpty()) {
                    appendLine("MCP Resources (${resources.size}):")
                    resources.take(10).forEach { appendLine("- `${it.uri}` (${it.serverName}): ${it.description}") }
                }
                if (prompts.isNotEmpty()) {
                    appendLine("MCP Prompts (${prompts.size}):")
                    prompts.take(10).forEach { appendLine("- `/${it.slashCommand}`: ${it.description}") }
                }
            }.trim()
        }
    )

    fun clientForConfig(cfg: LlmConfig, allowFailover: Boolean = true): LlmClient {
        return when (cfg.providerType) {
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

    val controlsNode = ControlsNode(
        toolRegistry = toolRegistry,
        fileAccessManager = fileAccessManager,
        hookEngine = hookEngine,
        workspaceTrustedProvider = { activeProjectTrustProvider() }
    )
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
        activePersonaPromptProvider = { personaEngine.findById(getActivePersonaId()).instructions },
        activeOutputStylePromptProvider = { outputStyleEngine.findById(loadStudioUxPreferences().activeOutputStyleId).systemDirective },
        workspaceTrustedProvider = { activeProjectTrustProvider() },
        roleConfigResolver = { isPlan, isSub, hint, base ->
            resolveRoleConfig(isPlanningTurn = isPlan, isSubagent = isSub, modelHint = hint, baseConfig = base)
        },
        orchestratorEnabledProvider = { loadRoleRoutingConfig().orchestratorEnabled },
        criticConfigProvider = { base ->
            resolveRoleConfig(isCritic = true, baseConfig = base) ?: base
        },
        pocketPaths = pocketPaths,
        brainDirectoryManager = brainDirectoryManager
    )

    fun buildIsolatedWorktreeEngine(isolatedDir: File): AgentGraphEngine {
        val isoFam = FileAccessManager(context, isolatedDir)
        val isoTerm = TerminalSessionManager(context, isolatedDir)
        val isoReg = ToolRegistry().apply {
            registerAll(createFileTools(isoFam))
            registerAll(createTerminalTools(isoTerm))
            registerAll(createCodeExecutionTools(isoFam))
            registerAll(createWebResearchTools(browserController, ragEngine))
            registerAll(createRagTools(ragEngine, isoFam))
            registerAll(createLocalGitTools(isolatedDir))
        }
        val isoHooks = HookEngine(isolatedDir)
        val isoControls = ControlsNode(
            toolRegistry = isoReg,
            fileAccessManager = isoFam,
            hookEngine = isoHooks,
            workspaceTrustedProvider = { activeProjectTrustProvider() }
        )
        return AgentGraphEngine(
            llmClientProvider = { activeLlmClient() },
            llmConfigProvider = { currentLlmConfig },
            toolRegistry = isoReg,
            checkpointStore = checkpointStore,
            traceStore = traceStore,
            controlsNode = isoControls,
            ragEngine = ragEngine,
            workspaceDir = isolatedDir,
            fileAccessManager = isoFam,
            hookEngine = isoHooks,
            llmClientForConfigProvider = { cfg -> clientForConfig(cfg, allowFailover = true) },
            secretHydrator = ::hydrateLlmConfigSecrets,
            workspaceTrustedProvider = { activeProjectTrustProvider() }
        )
    }
    val multiAgentCoordinator = com.pocket.app.core.multiagent.MultiAgentCoordinator(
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

    val dynamicWorkflowEngine = DynamicWorkflowEngine(
        toolInvoker = { toolName, argsJson ->
            val tool = toolRegistry.get(toolName)
                ?: return@DynamicWorkflowEngine "Error: Tool '$toolName' not found."
            val policy = loadPermissionPolicy()
            if (tool.definition.riskLevel != com.pocket.app.core.model.ToolRiskLevel.READ_ONLY &&
                tool.definition.riskLevel != com.pocket.app.core.model.ToolRiskLevel.NETWORK_READ &&
                policy.mode != com.pocket.app.core.model.PermissionMode.UNRESTRICTED
            ) {
                return@DynamicWorkflowEngine "Error: Tool '$toolName' requires interactive approval outside run_workflow."
            }
            val res = tool.execute(argsJson, ToolExecutionContext("workflow", policy))
            if (res.success) res.output else "Error: ${res.errorMessage ?: "failed"}"
        },
        agentInvoker = { prompt, role, modelHint ->
            val cfg = resolveRoleConfig(isSubagent = true, modelHint = modelHint) ?: currentLlmConfig
            val client = clientForConfig(cfg, allowFailover = true)
            val resp = client.generate(
                LlmRequest(
                    messages = listOf(
                        ChatMessage("wf-sys", com.pocket.app.core.model.ChatRole.SYSTEM, "You are workflow worker '$role'. Be concise and factual."),
                        ChatMessage("wf-usr", com.pocket.app.core.model.ChatRole.USER, prompt)
                    ),
                    tools = emptyList(),
                    config = cfg
                )
            )
            resp.content
        }
    )

    init {
        toolRegistry.registerAll(
            createArtifactTools(
                artifactManager = artifactManager,
                onArtifactSaved = { tid, art ->
                    graphEngine.recordThreadArtifact(tid, art)
                    onArtifactChanged?.invoke(tid, art)
                }
            )
        )
        toolRegistry.registerAll(
            createHarnessMetaTools(
                workspaceDir = workspaceDir,
                graphEngineProvider = { graphEngine },
                skillEngine = skillEngine,
                customAgentRegistry = customAgentRegistry,
                subagentConfigResolver = { hint -> resolveRoleConfig(isSubagent = true, modelHint = hint) },
                customThemeManager = customThemeManager,
                onThemeCreated = { preset -> onCustomThemeActivated?.invoke(preset) },
                worktreeManager = worktreeSandboxManager,
                scheduleManager = customScheduleManager,
                worktreeEngineBuilder = ::buildIsolatedWorktreeEngine,
                onWorktreeRecorded = { tid, wt ->
                    graphEngine.recordThreadWorktree(tid, wt)
                    onWorktreeChanged?.invoke(tid, wt)
                },
                onScheduleCreated = { onScheduleChanged?.invoke() },
                toolRegistryProvider = { toolRegistry }
            )
        )
        toolRegistry.register(createDynamicWorkflowTool(dynamicWorkflowEngine))
        syncPortableConfigJson()
        syncProjectFilesToDisk()
        mcpClientManager.syncPortableMcpConfigJson()
        installCrashLogHandler()
        seedInitialWorkspaceIfEmpty()
    }

    private fun installCrashLogHandler() {
        runCatching {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                crashLogStore.recordCrash(throwable, threadName = thread.name, tag = "uncaught")
                prev?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun seedInitialWorkspaceIfEmpty() {
        val readme = File(workspaceDir, "welcome.md")
        if (!readme.exists()) {
            readme.writeText(
                """
                # Pocket Workspace

                This directory is the sandbox workspace for your mobile AI harness.
                - Use `@file`, `@folder`, `@browser`, `@terminal`, `@url`, or `@model` inside the chatbox.
                - Stack skills like `/grill-me` + `/plan` directly in Chat, or customize `.pocket/config/skills/`, `.pocket/config/plugins/`, `.pocket/config/personas/`, `.pocket/config/agents/`, and `.pocket/config/hooks.json` (workspace `.agents/`, `.claude/`, `.harness/` overrides also supported).
                - Connect any Cloud API key or LAN endpoint (Ollama, LM Studio, vLLM) and try Multi-Model Role Routing inside `[✦ Model ▾]`.
                """.trimIndent()
            )
        }
    }
}
