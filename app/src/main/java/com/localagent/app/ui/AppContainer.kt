package com.localagent.app.ui

import android.content.Context
import com.localagent.app.core.evals.EvalSuite
import com.localagent.app.core.evals.TracingRecorder
import com.localagent.app.core.github.AppUpdater
import com.localagent.app.core.github.GitHubClient
import com.localagent.app.core.github.createGitHubTools
import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.graph.ControlsNode
import com.localagent.app.core.guardrails.HookEngine
import com.localagent.app.core.llm.*
import com.localagent.app.core.mcp.LocalMcpServer
import com.localagent.app.core.mcp.McpClientManager
import com.localagent.app.core.model.LocalModelInfo
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.skills.CustomAgentRegistry
import com.localagent.app.core.skills.SkillEngine
import com.localagent.app.core.storage.*
import com.localagent.app.core.tools.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Clean manual DI container wiring all 10 roadmap layers + Dual-Tier Harness +
 * 14-Provider Multi-Key Cloud Hub + Role Routing + Custom Subagents & Lifecycle Hooks.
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
    val customAgentRegistry = CustomAgentRegistry(workspaceDir)
    val hookEngine = HookEngine(workspaceDir)
    val providerHealthTracker = ProviderHealthTracker()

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
        registerAll(createCodeExecutionTools(fileAccessManager))
        registerAll(createWebResearchTools(browserController, ragEngine))
        registerAll(createBrowserTools(browserController))
        registerAll(createRagTools(ragEngine, fileAccessManager))
        registerAll(createGitHubTools(githubClient) { getGitHubDefaultRepo() })
        registerAll(createAndroidOperatorTools(context, fileAccessManager))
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

    // --- Role-Based Multi-API Routing (Plan / Act / Subagent) ---
    fun loadRoleRoutingConfig(): ModelRoleRoutingConfig {
        val raw = llmPrefs.getString("role_routing_config", null) ?: return ModelRoleRoutingConfig()
        return runCatching { prefsJson.decodeFromString<ModelRoleRoutingConfig>(raw) }
            .getOrDefault(ModelRoleRoutingConfig())
    }

    fun saveRoleRoutingConfig(config: ModelRoleRoutingConfig) {
        runCatching {
            llmPrefs.edit().putString("role_routing_config", prefsJson.encodeToString(config)).apply()
        }
    }

    // --- Multi-Key & Multi-Model Cloud Roster (100% backward-compatible migration) ---
    fun listSavedCloudProfiles(): List<SavedCloudProfile> {
        val raw = llmPrefs.getString("cloud_profiles", null)
        val savedList = if (!raw.isNullOrBlank()) {
            runCatching { prefsJson.decodeFromString<List<SavedCloudProfile>>(raw) }
                .getOrDefault(emptyList())
        } else emptyList()

        val normalizedSaved = savedList.map { p ->
            val preset = CloudProviderCatalog.byId(p.presetId)
            val effId = p.effectiveId()
            val pins = if (p.pinnedModels.isNotEmpty()) p.pinnedModels else preset?.suggestedModels.orEmpty()
            p.copy(
                profileId = effId,
                accountLabel = p.accountLabel.ifBlank { preset?.shortName ?: p.displayName },
                pinnedModels = (listOf(p.modelName) + pins).filter { it.isNotBlank() }.distinct()
            )
        }

        val githubPat = getGitHubPat().orEmpty()
        val result = mutableListOf<SavedCloudProfile>()
        val seenIds = mutableSetOf<String>()

        // Preserve all presets in catalog order, plus any additional multi-key accounts for each preset
        for (preset in CloudProviderCatalog.presets) {
            val matches = normalizedSaved.filter { it.presetId == preset.id }
            if (matches.isNotEmpty()) {
                for (m in matches) {
                    val patched = if (preset.id == "github" && m.apiKey.isBlank() && githubPat.isNotBlank()) {
                        m.copy(apiKey = githubPat)
                    } else m
                    if (seenIds.add(patched.effectiveId())) {
                        result.add(patched)
                    }
                }
            } else {
                val defaultKey = if (preset.id == "github") githubPat else ""
                val def = CloudProviderCatalog.defaultProfileFor(preset, fallbackApiKey = defaultKey)
                if (seenIds.add(def.effectiveId())) {
                    result.add(def)
                }
            }
        }
        // Keep any custom profiles whose presetId is non-standard
        for (extra in normalizedSaved) {
            if (seenIds.add(extra.effectiveId())) {
                result.add(extra)
            }
        }
        return result
    }

    private fun persistCloudProfilesList(profiles: List<SavedCloudProfile>) {
        runCatching {
            llmPrefs.edit().putString("cloud_profiles", prefsJson.encodeToString(profiles)).apply()
        }
    }

    fun saveCloudProfile(profile: SavedCloudProfile) {
        val preset = CloudProviderCatalog.byId(profile.presetId)
        val normalized = profile.copy(
            profileId = profile.effectiveId(),
            accountLabel = profile.accountLabel.ifBlank { preset?.shortName ?: profile.displayName },
            pinnedModels = (listOf(profile.modelName) + profile.pinnedModels.ifEmpty { preset?.suggestedModels.orEmpty() })
                .map { it.trim() }.filter { it.isNotBlank() }.distinct()
        )
        val current = listSavedCloudProfiles().toMutableList()
        val idx = current.indexOfFirst { it.effectiveId() == normalized.effectiveId() }
        if (idx >= 0) {
            current[idx] = normalized
        } else {
            current.add(normalized)
        }
        persistCloudProfilesList(current)
    }

    /**
     * Multi-Key Connect: if pasting a key for an empty preset or matching an existing key, updates it;
     * if pasting a SECOND distinct key for an already-connected provider, appends a new account profile!
     */
    fun connectApiKeyProfile(
        rawKey: String,
        overridePresetId: String? = null,
        customLabel: String? = null
    ): SavedCloudProfile? {
        val key = rawKey.trim()
        if (key.isBlank()) return null
        val preset = overridePresetId?.let { CloudProviderCatalog.byId(it) }
            ?: CloudProviderCatalog.detectFromApiKey(key)
            ?: return null

        val all = listSavedCloudProfiles()
        val sameKey = all.firstOrNull { it.presetId == preset.id && it.apiKey.trim() == key }
        if (sameKey != null) {
            saveCloudProfile(sameKey)
            return sameKey
        }
        val emptySlot = all.firstOrNull { it.presetId == preset.id && it.apiKey.isBlank() }
        if (emptySlot != null) {
            val filled = emptySlot.copy(
                apiKey = key,
                baseUrl = preset.baseUrl,
                modelName = emptySlot.modelName.ifBlank { preset.defaultModel },
                accountLabel = customLabel?.takeIf { it.isNotBlank() } ?: preset.shortName,
                pinnedModels = (listOf(preset.defaultModel) + preset.suggestedModels).distinct(),
                enabledForFailover = true
            )
            saveCloudProfile(filled)
            return filled
        }
        // Additional distinct key for same provider -> add as new account!
        val existingCount = all.count { it.presetId == preset.id }
        val newId = "${preset.id}-${UUID.randomUUID().toString().take(4)}"
        val label = customLabel?.takeIf { it.isNotBlank() } ?: "${preset.shortName} #${existingCount + 1}"
        val created = SavedCloudProfile(
            presetId = preset.id,
            displayName = "${preset.displayName} (#${existingCount + 1})",
            baseUrl = preset.baseUrl,
            modelName = preset.defaultModel,
            apiKey = key,
            contextLength = preset.defaultContextLength,
            maxTokens = preset.defaultMaxTokens,
            enabledForFailover = true,
            profileId = newId,
            accountLabel = label,
            pinnedModels = preset.suggestedModels
        )
        saveCloudProfile(created)
        return created
    }

    fun togglePinnedCloudModel(profileId: String, modelId: String): SavedCloudProfile? {
        val cleanModel = modelId.trim()
        if (cleanModel.isBlank()) return null
        val all = listSavedCloudProfiles()
        val target = all.firstOrNull { it.effectiveId() == profileId } ?: return null
        val preset = CloudProviderCatalog.byId(target.presetId)
        val currentPins = target.rosterModels(preset).toMutableList()
        if (currentPins.contains(cleanModel)) {
            if (currentPins.size > 1 && cleanModel != target.modelName) {
                currentPins.remove(cleanModel)
            }
        } else {
            currentPins.add(cleanModel)
        }
        val updated = target.copy(pinnedModels = currentPins.distinct())
        saveCloudProfile(updated)
        return updated
    }

    fun deleteCloudProfile(profileId: String) {
        val all = listSavedCloudProfiles().toMutableList()
        val idx = all.indexOfFirst { it.effectiveId() == profileId }
        if (idx < 0) return
        val victim = all[idx]
        val samePresetCount = all.count { it.presetId == victim.presetId }
        if (samePresetCount > 1) {
            all.removeAt(idx)
        } else {
            // Reset base preset slot to empty key instead of removing preset from catalog
            val preset = CloudProviderCatalog.byId(victim.presetId)
            if (preset != null) {
                all[idx] = CloudProviderCatalog.defaultProfileFor(preset)
            } else {
                all.removeAt(idx)
            }
        }
        persistCloudProfilesList(all)
    }

    fun listSelectableModelTargets(
        installedModels: List<LocalModelInfo> = modelRegistryStore.listModels(),
        loadedGgufPath: String = LlamaCppBridge.loadedPath(),
        activeConfig: LlmConfig = currentLlmConfig
    ): List<SelectableModelTarget> {
        val targets = mutableListOf<SelectableModelTarget>()
        val activeProfileId = activeConfig.activeCloudProfileId.ifBlank { activeConfig.activeCloudPresetId }

        for (prof in listSavedCloudProfiles()) {
            val preset = CloudProviderCatalog.byId(prof.presetId)
            val requiresKey = preset?.requiresApiKey ?: true
            if (!prof.isReady(requiresKey)) continue
            val effId = prof.effectiveId()
            val badge = prof.friendlyAccountName(preset)
            val handlePrefix = effId.lowercase().replace(Regex("[^a-z0-9_-]"), "")
            for (m in prof.rosterModels(preset)) {
                val friendly = CloudProviderCatalog.formatFriendlyModelName(m)
                val mention = if (m.equals("openrouter/free", ignoreCase = true) && effId == "openrouter") {
                    "openrouter/free"
                } else {
                    "$handlePrefix/${friendly.lowercase().replace(' ', '-')}"
                }
                val isAct = activeConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE &&
                    activeProfileId == effId &&
                    activeConfig.modelName.equals(m, ignoreCase = true)
                targets.add(
                    SelectableModelTarget(
                        targetId = "cloud:$effId:$m",
                        mentionHandle = mention,
                        shortLabel = friendly,
                        providerBadge = badge,
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        profileId = effId,
                        presetId = prof.presetId,
                        modelName = m,
                        isActive = isAct
                    )
                )
            }
        }

        for (local in installedModels) {
            val isAct = activeConfig.providerType == ModelProviderType.LOCAL_GGUF &&
                loadedGgufPath == local.filePath
            val cleanName = local.name.lowercase().replace(Regex("[^a-z0-9._-]"), "-")
            targets.add(
                SelectableModelTarget(
                    targetId = "gguf:${local.id}",
                    mentionHandle = "gguf/$cleanName",
                    shortLabel = local.name,
                    providerBadge = "GGUF",
                    providerType = ModelProviderType.LOCAL_GGUF,
                    modelName = local.name,
                    localGguf = local,
                    isActive = isAct
                )
            )
        }
        return targets
    }

    fun resolveConfigForTarget(target: SelectableModelTarget, baseConfig: LlmConfig = currentLlmConfig): LlmConfig {
        return when (target.providerType) {
            ModelProviderType.OPENAI_COMPATIBLE -> {
                val prof = listSavedCloudProfiles().firstOrNull { it.effectiveId() == target.profileId }
                if (prof != null) {
                    baseConfig.copy(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = OpenAiCompatibleClient.normalizeBaseUrl(prof.baseUrl),
                        apiKey = prof.apiKey.trim(),
                        modelName = target.modelName,
                        contextLength = prof.contextLength.coerceAtLeast(8192),
                        maxTokens = prof.maxTokens.coerceAtLeast(1024),
                        activeCloudPresetId = prof.presetId,
                        activeCloudProfileId = prof.effectiveId()
                    )
                } else {
                    baseConfig.copy(modelName = target.modelName)
                }
            }
            ModelProviderType.LOCAL_GGUF -> {
                baseConfig.copy(
                    providerType = ModelProviderType.LOCAL_GGUF,
                    modelName = target.modelName,
                    contextLength = baseConfig.performancePreset.contextLength,
                    maxTokens = baseConfig.performancePreset.maxTokens
                )
            }
            ModelProviderType.MOCK -> baseConfig.copy(providerType = ModelProviderType.MOCK)
        }
    }

    /**
     * Phase & Role-Based Multi-API Resolver (Claude Code `opusplan` + Cline Plan/Act + Subagent model tiers).
     */
    fun resolveRoleConfig(
        isPlanningTurn: Boolean = false,
        isSubagent: Boolean = false,
        modelHint: String? = null,
        baseConfig: LlmConfig = currentLlmConfig
    ): LlmConfig? {
        val targets = listSelectableModelTargets(activeConfig = baseConfig)
        if (targets.isEmpty()) return null
        val routing = loadRoleRoutingConfig()

        // 1) Explicit model hint from custom subagent YAML (`model: fast | reasoning | <handle>`)
        val hint = modelHint?.trim().orEmpty()
        if (hint.isNotBlank() && !hint.equals("default", ignoreCase = true)) {
            when (hint.lowercase()) {
                "reasoning", "plan" -> {
                    targets.firstOrNull { it.targetId == routing.planningTargetId }?.let {
                        return resolveConfigForTarget(it, baseConfig)
                    }
                }
                "fast", "act" -> {
                    val chosen = targets.firstOrNull { it.targetId == routing.subagentTargetId }
                        ?: targets.firstOrNull { it.targetId == routing.executionTargetId }
                    if (chosen != null) return resolveConfigForTarget(chosen, baseConfig)
                }
                else -> {
                    targets.firstOrNull {
                        it.targetId.equals(hint, ignoreCase = true) ||
                            it.mentionHandle.equals(hint, ignoreCase = true) ||
                            it.modelName.equals(hint, ignoreCase = true) ||
                            it.shortLabel.equals(hint, ignoreCase = true)
                    }?.let { return resolveConfigForTarget(it, baseConfig) }
                }
            }
        }

        // 2) Role-bound target ID
        val desiredTargetId = when {
            isSubagent -> routing.subagentTargetId.ifBlank { routing.executionTargetId }
            isPlanningTurn -> routing.planningTargetId
            else -> routing.executionTargetId
        }
        if (desiredTargetId.isBlank()) return null
        val found = targets.firstOrNull { it.targetId == desiredTargetId } ?: return null
        return resolveConfigForTarget(found, baseConfig)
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

        // 2) Cross-Provider & Multi-Key Failover across all ready saved cloud profiles
        for (profile in listSavedCloudProfiles()) {
            val preset = CloudProviderCatalog.byId(profile.presetId)
            val requiresKey = preset?.requiresApiKey ?: true
            if (!profile.enabledForFailover || !profile.isReady(requiresKey)) continue
            if (profile.presetId == "custom" && profile.baseUrl.contains("127.0.0.1")) continue
            list.add(
                FailoverCandidate(
                    id = profile.effectiveId(),
                    label = "${profile.friendlyAccountName(preset)} (${profile.modelName})",
                    client = openAiCompatibleClient,
                    config = activeConfig.copy(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = profile.baseUrl,
                        apiKey = profile.apiKey,
                        modelName = profile.modelName,
                        contextLength = profile.contextLength,
                        maxTokens = profile.maxTokens,
                        activeCloudPresetId = profile.presetId,
                        activeCloudProfileId = profile.effectiveId()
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
        llmClientForConfigProvider = { cfg -> clientForConfig(cfg, allowFailover = true) }
    )
    val multiAgentCoordinator = com.localagent.app.core.multiagent.MultiAgentCoordinator(
        graphEngine = graphEngine,
        traceStore = traceStore,
        llmConfigProvider = { currentLlmConfig },
        selectableCloudTargetsProvider = { listSelectableModelTargets() },
        configResolver = { target, base -> resolveConfigForTarget(target, base) },
        llmClientProvider = { activeLlmClient() }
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
                - Stack skills like `/grill-me` + `/plan` directly in Chat, or customize `.harness/skills/`, `.harness/agents/` (`.claude/agents/`), and `.harness/hooks.json`.
                - Try Multi-API Role Routing (`Plan` vs `Act` vs `Subagent`) inside `[✦ Model ▾]`.
                """.trimIndent()
            )
        }
    }
}
