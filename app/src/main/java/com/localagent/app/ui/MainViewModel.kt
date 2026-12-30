package com.localagent.app.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.localagent.app.core.bridges.ShizukuStatus
import com.localagent.app.core.bridges.UsbOtgBridgeStatus
import com.localagent.app.core.evals.EvalReport
import com.localagent.app.core.evals.HarnessBenchmarkReport
import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.core.i18n.AppLanguage
import com.localagent.app.core.marketplace.MarketplaceItem
import com.localagent.app.core.mcp.McpDiscoveredResource
import com.localagent.app.core.mcp.McpDiscoveredToolInfo
import com.localagent.app.core.runtime.AutomationScheduler
import com.localagent.app.core.runtime.ScheduledAutomationConfig
import com.localagent.app.core.storage.BackupManager
import com.localagent.app.core.theme.LauncherIconSwitcher
import com.localagent.app.core.tools.BrowserNavigationSource
import com.localagent.app.core.tools.ImageAttachmentHelper
import com.localagent.app.core.llm.CloudProviderCatalog
import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.ContextPinResolver
import com.localagent.app.core.llm.ContextTokenBreakdown
import com.localagent.app.core.llm.CpuTopology
import com.localagent.app.core.llm.GgufRamEstimate
import com.localagent.app.core.llm.ModelHubRepository
import com.localagent.app.core.llm.LlamaCppBridge
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LlmRequest
import com.localagent.app.core.llm.ModelRoleRoutingConfig
import com.localagent.app.core.llm.PerformancePreset
import com.localagent.app.core.llm.ProviderHealthStats
import com.localagent.app.core.llm.SavedCloudProfile
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.llm.TokenBudgetManager
import com.localagent.app.core.model.*
import com.localagent.app.core.rag.RagSearchHit
import com.localagent.app.core.runtime.AgentRuntimeService
import com.localagent.app.core.skills.CustomAgentSpec
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.core.skills.PersonaEngine
import com.localagent.app.core.skills.StudioPersona
import com.localagent.app.core.storage.StorageHealthStats
import com.localagent.app.core.tools.SafFolderGrant
import com.localagent.app.core.tools.UnifiedFileEntry
import com.localagent.app.ui.coordinators.ChatSessionCoordinator
import com.localagent.app.ui.coordinators.ModelsCoordinator
import com.localagent.app.ui.coordinators.WorkspaceLabCoordinator
import com.localagent.app.ui.theme.ThemePreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.localagent.app.ui.components.ClipboardFormatter
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ToolActivityItem(
    val id: String,
    val toolName: String,
    val status: String,
    val preview: String
)

data class UndoableDeleteBanner(
    val id: String,
    val message: String
)

data class MainUiState(
    val threadId: String = "thread-${UUID.randomUUID().toString().take(8)}",
    val messages: List<ChatMessage> = emptyList(),
    val currentPlan: ExecutionPlan? = null,
    val pendingApproval: PendingApproval? = null,
    val pendingQuestion: PendingUserQuestion? = null,
    val resumableThreads: List<CheckpointRecord> = emptyList(),
    val allThreads: List<CheckpointRecord> = emptyList(),
    val threadMetadata: Map<String, ThreadMetadata> = emptyMap(),
    val projects: List<ProjectFolder> = emptyList(),
    val activeProjectId: String? = null,
    val availableSkills: List<HarnessSkill> = emptyList(),
    val customAgents: List<CustomAgentSpec> = emptyList(),
    val activeSkillBadge: String? = null,
    val activeTurnModelLabel: String? = null,
    val quickConnecting: Boolean = false,
    val contextUsedTokens: Int = 0,
    val contextMaxTokens: Int = 32768,
    val streamingText: String = "",
    val streamingThinking: String = "",
    val draftingToolName: String? = null,
    val thoughtDurationMs: Long = 0L,
    val lastPerfSummary: String = "",
    val cpuTopology: CpuTopology = CpuTopology(8, 4, 4, 7),
    val toolActivity: List<ToolActivityItem> = emptyList(),
    val guardrailWarnings: List<String> = emptyList(),
    val multiAgentStatus: Map<SpecialistRole, String> = emptyMap(),
    val isRunning: Boolean = false,
    val activeNodeLabel: String = "IDLE",
    val policy: PermissionPolicy = PermissionPolicy(),
    val agentMode: AgentMode = AgentMode.SINGLE,
    val llmConfig: LlmConfig = LlmConfig(providerType = ModelProviderType.MOCK, modelName = "mock-offline-agent"),
    val nativeBackendCompiled: Boolean = false,
    val loadedGgufPath: String = "",
    val loadedLoraPath: String = "",
    val loraScale: Float = 1.0f,
    val installedModels: List<LocalModelInfo> = emptyList(),
    val curatedModels: List<ModelCatalogEntry> = emptyList(),
    val cloudProfiles: List<SavedCloudProfile> = emptyList(),
    val selectableModels: List<SelectableModelTarget> = emptyList(),
    val roleRouting: ModelRoleRoutingConfig = ModelRoleRoutingConfig(),
    val providerHealth: Map<String, ProviderHealthStats> = emptyMap(),
    val fetchedCloudModels: Map<String, List<String>> = emptyMap(),
    val fetchingCloudModelsFor: String? = null,
    val testingCloudPresetId: String? = null,
    val cloudTestStatus: String? = null,
    val hfSearchResults: List<HfModelSearchResult> = emptyList(),
    val hfRepoFiles: Map<String, List<HfRepoFile>> = emptyMap(),
    val hfSearching: Boolean = false,
    val loadingRepoFilesId: String? = null,
    val loadingModelId: String? = null,
    val hfTokenSet: Boolean = false,
    val activeDownload: DownloadProgress? = null,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val totalRamBytes: Long = 0L,
    val availRamBytes: Long = 0L,
    val workspaceEntries: List<UnifiedFileEntry> = emptyList(),
    val safGrants: List<SafFolderGrant> = emptyList(),
    val allFilesPermissionGranted: Boolean = false,
    val ragDocs: List<RagDocumentRecord> = emptyList(),
    val ragSearchResults: List<RagSearchHit> = emptyList(),
    val notes: List<NoteRecord> = emptyList(),
    val tasks: List<TaskRecord> = emptyList(),
    val mcpServers: List<McpServerConfig> = emptyList(),
    val discoveredMcpTools: List<String> = emptyList(),
    val mcpServerHealth: Map<String, McpServerHealth> = emptyMap(),
    val traces: List<TraceSpan> = emptyList(),
    val evalReport: EvalReport? = null,
    val evalRunning: Boolean = false,
    val benchmarkReport: HarnessBenchmarkReport? = null,
    val benchmarkRunning: Boolean = false,
    val githubDefaultRepo: String = com.localagent.app.core.github.AppUpdater.DEFAULT_REPO,
    val githubPatSet: Boolean = false,
    val latestRelease: GitHubReleaseInfo? = null,
    val updateAvailable: Boolean = false,
    val checkingUpdate: Boolean = false,
    val updateDownloadProgress: DownloadProgress? = null,
    // Wave 1 Add-On Pack 1: Security & Storage Health
    val storageHealth: StorageHealthStats? = null,
    val snapshotDiskBytes: Long = 0L,
    val securityAuditEvents: List<SecurityAuditEvent> = emptyList(),
    val keystoreHardwareBacked: Boolean = false,
    // Wave 1 Add-On Pack 2: Smart GGUF RAM Estimator & Quick Benchmark
    val localBenchmarkResult: LlamaCppBridge.LocalBenchmarkResult? = null,
    val isBenchmarkingLocal: Boolean = false,
    val lowMemoryNotice: String? = null,
    // Wave 1 Add-On Pack 3: Granular File Rollback Inspector
    val threadSnapshots: List<FileRollbackSnapshot> = emptyList(),
    // Wave 2 Add-On Packs: Telemetry, Studio Personas, Message Bookmarks & App Shortcuts
    val tokenBreakdown: ContextTokenBreakdown = ContextTokenBreakdown(),
    val availablePersonas: List<StudioPersona> = emptyList(),
    val activePersonaId: String = PersonaEngine.DEFAULT_PERSONA_ID,
    val bookmarks: List<BookmarkedMessage> = emptyList(),
    val pendingShortcutAction: String? = null,
    // Wave 3 (v1.4.8): Full-Text Search, RAG Collections, MCP Explorer & Scheduled Automations
    val matchingThreadIds: Set<String>? = null,
    val ragCollections: List<String> = listOf("default"),
    val selectedRagCollection: String = "all",
    val mcpToolInfos: List<McpDiscoveredToolInfo> = emptyList(),
    val mcpResources: List<McpDiscoveredResource> = emptyList(),
    val mcpExplorerOutput: String? = null,
    val automations: List<ScheduledAutomationConfig> = emptyList(),
    // v1.4.11 Antigravity Native Parity Suite: Layout, Input Bar, Power, i18n, Bridges & Marketplace
    val studioPrefs: StudioUxPreferences = StudioUxPreferences(),
    val shizukuStatus: ShizukuStatus = ShizukuStatus(),
    val usbOtgStatus: UsbOtgBridgeStatus = UsbOtgBridgeStatus(),
    val marketplaceItems: List<MarketplaceItem> = emptyList(),
    val installedMarketplaceIds: Set<String> = emptySet(),
    val busyMarketplaceIds: Set<String> = emptySet(),
    val isImportingCatalog: Boolean = false,
    // v1.4.13 Antigravity Dec 2026 Full Parity Suite
    val activeSideQuestion: SideQuestionTurn? = null,
    val availableThemes: List<com.localagent.app.core.theme.CustomThemePreset> = com.localagent.app.core.theme.CustomThemeManager.BUILT_IN_PRESETS,
    val activeThemePreset: com.localagent.app.core.theme.CustomThemePreset = com.localagent.app.core.theme.CustomThemeManager.BUILT_IN_PRESETS.first(),
    val activeProjectTrusted: Boolean = true,
    val pausedPluginIds: Set<String> = emptySet(),
    val pairedWorkstations: List<PairedWorkstation> = emptyList(),
    val activeWorkstationId: String = "",
    val swarmBoard: List<SwarmBoardMessage> = emptyList(),
    // v1.4.14 Full Claude Code + Antigravity Beginner-to-Latest Suite
    val activeFocus: String = "",
    val threadArtifacts: List<AgentArtifactRecord> = emptyList(),
    val threadWorktrees: List<SubagentWorktreeRecord> = emptyList(),
    val customSchedules: List<com.localagent.app.core.runtime.CustomPromptSchedule> = emptyList(),
    val availableOutputStyles: List<com.localagent.app.core.skills.OutputStylePreset> = com.localagent.app.core.skills.OutputStyleEngine.BUILT_IN_STYLES,
    val mcpPrompts: List<com.localagent.app.core.mcp.McpDiscoveredPrompt> = emptyList(),
    val pendingUndo: UndoableDeleteBanner? = null,
    val statusBanner: String? = null
)

private sealed class DeferredDeleteTask {
    abstract val id: String
    abstract val label: String
    data class Thread(override val id: String, override val label: String, val threadId: String, val wasActive: Boolean) : DeferredDeleteTask()
    data class Project(override val id: String, override val label: String, val projectId: String) : DeferredDeleteTask()
    data class Note(override val id: String, override val label: String, val noteId: String) : DeferredDeleteTask()
    data class Task(override val id: String, override val label: String, val taskId: String) : DeferredDeleteTask()
    data class RagDoc(override val id: String, override val label: String, val docId: String) : DeferredDeleteTask()
}

internal fun tryAcquireBusyMarketplaceId(current: Set<String>, itemId: String): Pair<Boolean, Set<String>> {
    return if (itemId in current) false to current else true to (current + itemId)
}

internal fun resolveInstantMemoryBubbleText(rawUserText: String?, entry: String): String {
    val trimmed = rawUserText?.trim().orEmpty()
    return if (trimmed.isNotEmpty()) trimmed else "#$entry"
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val container = AppContainer(application.applicationContext)
    val chatCoordinator = ChatSessionCoordinator(container)
    val workspaceLabCoordinator = WorkspaceLabCoordinator(container)
    val modelsCoordinator = ModelsCoordinator(container)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _streamingState = MutableStateFlow(StreamingUiState())
    val streamingState: StateFlow<StreamingUiState> = _streamingState.asStateFlow()

    val composerDraft: StateFlow<ComposerDraftState> = chatCoordinator.draft

    val terminalLines = container.terminalManager.lines
    val browserUiState = container.browserController.uiState

    private var runJob: Job? = null
    private var downloadJob: Job? = null
    private var refreshJob: Job? = null
    private var undoCommitJob: Job? = null
    @Volatile
    private var pendingDeleteTask: DeferredDeleteTask? = null
    private val pendingHiddenThreadIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pendingHiddenProjectIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pendingHiddenNoteIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pendingHiddenTaskIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pendingHiddenRagDocIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var lastDownloadSpec: List<String>? = null
    private var runStartMs: Long = 0L

    init {
        val persistedPolicy = container.loadPermissionPolicy()
        val persistedStudioPrefs = container.loadStudioUxPreferences()
        val loadedThemes = container.customThemeManager.listThemes()
        val activeTheme = container.customThemeManager.findById(persistedStudioPrefs.activeThemePresetId)
        val stations = container.workstationBridgeManager.listWorkstations()
        AgentRuntimeService.updatePowerPrefs(persistedStudioPrefs.power)
        _uiState.update {
            it.copy(
                llmConfig = container.currentLlmConfig,
                policy = persistedPolicy,
                studioPrefs = persistedStudioPrefs,
                cpuTopology = container.cpuTopology,
                availableThemes = loadedThemes,
                activeThemePreset = activeTheme,
                pairedWorkstations = stations,
                activeWorkstationId = persistedStudioPrefs.activeWorkstationId,
                pausedPluginIds = container.workspaceTrustManager.pausedPlugins()
            )
        }
        container.activeProjectTrustProvider = {
            val s = _uiState.value
            val proj = s.projects.firstOrNull { it.id == s.activeProjectId }
            container.workspaceTrustManager.isProjectTrusted(proj)
        }
        container.onCustomThemeActivated = { saved ->
            selectThemePreset(saved.id)
        }
        container.onArtifactChanged = { tid, art ->
            if (tid == _uiState.value.threadId) {
                _uiState.update { cur ->
                    cur.copy(threadArtifacts = listOf(art) + cur.threadArtifacts.filterNot { it.id == art.id })
                }
            }
        }
        container.onWorktreeChanged = { tid, wt ->
            if (tid == _uiState.value.threadId) {
                _uiState.update { cur ->
                    cur.copy(threadWorktrees = listOf(wt) + cur.threadWorktrees.filterNot { it.worktreeId == wt.worktreeId })
                }
            }
        }
        container.onScheduleChanged = {
            _uiState.update { it.copy(customSchedules = container.customScheduleManager.listSchedules()) }
        }
        container.browserController.policyProvider = { _uiState.value.policy }
        container.persistentWebViewHost?.setDesktopMode(
            persistedStudioPrefs.browserDesktopMode,
            reloadIfChanged = false
        )
        AgentRuntimeService.onStopRequested = { stopRun() }
        container.onFailoverNotice = { msg ->
            _uiState.update { it.copy(statusBanner = msg) }
        }
        refreshAllState()
        refreshSystemBridges()
        refreshMarketplaceCatalog()
        viewModelScope.launch {
            val tools = container.mcpClientManager.refreshAndRegisterAll()
            val prompts = container.mcpClientManager.discoveredPrompts()
            _uiState.update {
                it.copy(
                    discoveredMcpTools = tools,
                    mcpToolInfos = container.mcpClientManager.discoveredToolInfos(),
                    mcpResources = container.mcpClientManager.discoveredResources(),
                    mcpPrompts = prompts,
                    mcpServerHealth = container.mcpClientManager.serverHealth()
                )
            }
            refreshAllState()
        }
    }

    override fun onCleared() {
        flushPendingDeleteBlocking()
        container.shutdown()
        AgentRuntimeService.onStopRequested = null
        container.onFailoverNotice = null
        super.onCleared()
    }

    fun refreshAllState() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val currentThreadId = _uiState.value.threadId
            val allFilesEnabled = _uiState.value.policy.allFilesAccessEnabled
            val snap = withContext(Dispatchers.IO) {
                workspaceLabCoordinator.loadFullSnapshot(currentThreadId, allFilesEnabled)
            }
            _uiState.update { cur ->
                val breakdown = chatCoordinator.computeTokenBreakdown(
                    messages = cur.messages,
                    policy = cur.policy,
                    config = snap.llmConfig,
                    ragDocCount = snap.ragDocs.size
                )
                val usedTok = TokenBudgetManager.estimateTokens(cur.messages)
                val maxTok = snap.llmConfig.contextLength.coerceAtLeast(1024)
                val activeProj = cur.projects.firstOrNull { it.id == cur.activeProjectId }
                val trusted = container.workspaceTrustManager.isProjectTrusted(activeProj)
                val latestCp = runCatching { container.checkpointStore.getLatestCheckpoint(currentThreadId)?.state }.getOrNull()
                val latestSwarm = latestCp?.swarmBoard ?: cur.swarmBoard
                val diskArtifacts = runCatching { container.artifactManager.listArtifacts(currentThreadId) }.getOrDefault(emptyList())
                val mergedArtifacts = (diskArtifacts + latestCp?.artifacts.orEmpty()).distinctBy { it.id }.sortedByDescending { it.updatedAtMs }
                val latestWorktrees = latestCp?.worktrees ?: cur.threadWorktrees
                val discoveredMcpPrompts = container.mcpClientManager.discoveredPrompts()
                val mcpPromptSkills = discoveredMcpPrompts.map { mp ->
                    HarnessSkill(
                        command = mp.slashCommand,
                        title = "MCP Prompt: ${mp.name} (${mp.serverName})",
                        description = mp.description.ifBlank { "Run MCP prompt ${mp.name} from ${mp.serverName}" },
                        filePath = "(mcp:${mp.serverId})",
                        instructions = "",
                        isRuntimeAction = true
                    )
                }
                val combinedSkills = (snap.availableSkills + mcpPromptSkills).distinctBy { it.command.lowercase() }
                cur.copy(
                    llmConfig = snap.llmConfig,
                    cpuTopology = container.cpuTopology,
                    activeProjectTrusted = trusted,
                    pausedPluginIds = container.workspaceTrustManager.pausedPlugins(),
                    availableThemes = container.customThemeManager.listThemes(),
                    activeThemePreset = container.customThemeManager.findById(cur.studioPrefs.activeThemePresetId),
                    availableOutputStyles = container.outputStyleEngine.listStyles(),
                    pairedWorkstations = container.workstationBridgeManager.listWorkstations(),
                    swarmBoard = latestSwarm,
                    threadArtifacts = mergedArtifacts,
                    threadWorktrees = latestWorktrees,
                    customSchedules = container.customScheduleManager.listSchedules(),
                    mcpPrompts = discoveredMcpPrompts,
                    nativeBackendCompiled = snap.nativeBackendCompiled,
                    loadedGgufPath = snap.loadedGgufPath,
                    loadedLoraPath = snap.loadedLoraPath,
                    installedModels = snap.installedModels,
                    curatedModels = snap.curatedModels,
                    cloudProfiles = snap.cloudProfiles,
                    selectableModels = snap.selectableModels,
                    roleRouting = snap.roleRouting,
                    providerHealth = snap.providerHealth,
                    contextUsedTokens = usedTok,
                    contextMaxTokens = maxTok,
                    tokenBreakdown = breakdown,
                    totalRamBytes = snap.totalRamBytes,
                    availRamBytes = snap.availRamBytes,
                    workspaceEntries = snap.workspaceEntries,
                    safGrants = snap.safGrants,
                    allFilesPermissionGranted = snap.allFilesPermissionGranted,
                    ragDocs = snap.ragDocs.filterNot { d -> d.docId in pendingHiddenRagDocIds },
                    ragCollections = snap.ragCollections,
                    automations = snap.automations,
                    notes = snap.notes.filterNot { n -> n.id in pendingHiddenNoteIds },
                    tasks = snap.tasks.filterNot { t -> t.id in pendingHiddenTaskIds },
                    mcpServers = snap.mcpServers,
                    traces = snap.traces,
                    githubDefaultRepo = snap.githubDefaultRepo,
                    githubPatSet = snap.githubPatSet,
                    hfTokenSet = snap.hfTokenSet,
                    themePreference = snap.themePreference,
                    resumableThreads = snap.resumableThreads.filterNot { r -> r.threadId in pendingHiddenThreadIds },
                    threadMetadata = snap.threadMetadata,
                    projects = snap.projects.filterNot { p -> p.id in pendingHiddenProjectIds },
                    activeProjectId = cur.activeProjectId?.takeIf { pid ->
                        pid !in pendingHiddenProjectIds && snap.projects.any { p -> p.id == pid }
                    } ?: snap.threadMetadata[cur.threadId]?.projectId?.takeIf { pid -> pid !in pendingHiddenProjectIds },
                    availableSkills = combinedSkills,
                    availablePersonas = snap.availablePersonas,
                    activePersonaId = snap.activePersonaId,
                    customAgents = snap.customAgents,
                    allThreads = snap.allThreads.filterNot { t -> t.threadId in pendingHiddenThreadIds },
                    bookmarks = snap.bookmarks,
                    securityAuditEvents = snap.securityAuditEvents,
                    threadSnapshots = snap.threadSnapshots,
                    storageHealth = snap.storageHealth,
                    snapshotDiskBytes = snap.snapshotDiskBytes,
                    keystoreHardwareBacked = snap.keystoreHardwareBacked
                )
            }
        }
    }

    // --- Wave 2: Hoisted Composer Draft, Quote-Reply, Personas, Bookmarks, Share-to-AI & Shortcuts ---
    fun updateDraftText(text: String) = chatCoordinator.updateDraftText(text)
    fun setDraftSkills(skills: List<String>) = chatCoordinator.setDraftSkills(skills)
    fun setDraftModels(models: List<SelectableModelTarget>) = chatCoordinator.setDraftModels(models)
    fun setDraftPins(pins: List<ComposerContextPin>) = chatCoordinator.setDraftPins(pins)
    fun quoteMessage(msg: ChatMessage) = chatCoordinator.setQuotedMessage(msg)
    fun clearQuote() = chatCoordinator.setQuotedMessage(null)
    fun clearDraft() = chatCoordinator.clearDraft()

    fun selectPersona(personaId: String) {
        viewModelScope.launch {
            val persona = withContext(Dispatchers.IO) {
                chatCoordinator.selectPersona(personaId)
                container.personaEngine.findById(personaId)
            }
            _uiState.update {
                it.copy(
                    activePersonaId = persona.id,
                    statusBanner = "Persona switched to ${persona.name}"
                )
            }
            refreshAllState()
        }
    }

    fun toggleMessageBookmark(message: ChatMessage) {
        val tid = _uiState.value.threadId
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) { chatCoordinator.toggleBookmark(tid, message) }
            val isNowBookmarked = updated.any { it.threadId == tid && it.messageId == message.id }
            _uiState.update {
                it.copy(
                    bookmarks = updated,
                    statusBanner = if (isNowBookmarked) "Bookmarked message" else "Removed bookmark"
                )
            }
        }
    }

    fun openBookmarkedThread(bookmark: BookmarkedMessage) {
        viewModelScope.launch {
            val rec = withContext(Dispatchers.IO) { container.checkpointStore.getLatestCheckpoint(bookmark.threadId) }
            if (rec != null) {
                openThread(rec)
            } else {
                _uiState.update { it.copy(statusBanner = "Bookmarked conversation no longer exists") }
            }
        }
    }

    fun pruneStaleToolOutputs() {
        val tid = _uiState.value.threadId
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { chatCoordinator.pruneStaleToolOutputsInThread(tid) }
            if (result == null) {
                _uiState.update { it.copy(statusBanner = "No saved tool outputs to prune in this chat.") }
                return@launch
            }
            val (msgs, savedChars) = result
            if (savedChars <= 0) {
                _uiState.update { it.copy(statusBanner = "Tool outputs are already compact.") }
            } else {
                _uiState.update {
                    it.copy(
                        messages = msgs,
                        statusBanner = "Pruned ~${savedChars / 4} tokens from older tool outputs"
                    )
                }
                refreshAllState()
            }
        }
    }

    fun handleIncomingShare(sharedText: String?, sharedUri: Uri?) {
        if (!sharedText.isNullOrBlank()) {
            val trimmed = sharedText.trim()
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                chatCoordinator.addDraftPin(
                    ComposerContextPin(
                        id = "url:${trimmed.lowercase()}",
                        type = com.localagent.app.core.llm.ContextPinType.URL,
                        label = "@url:${trimmed.removePrefix("https://").removePrefix("http://").take(28)}",
                        value = trimmed
                    )
                )
                _uiState.update { it.copy(statusBanner = "Attached shared URL to chat composer") }
            } else {
                chatCoordinator.appendDraftText(trimmed)
                _uiState.update { it.copy(statusBanner = "Inserted shared text into chat composer") }
            }
        }
        if (sharedUri != null) {
            attachDocumentUri(sharedUri) { relPath ->
                chatCoordinator.addDraftPin(
                    ComposerContextPin(
                        id = "file:$relPath",
                        type = com.localagent.app.core.llm.ContextPinType.FILE,
                        label = "@file:${relPath.substringAfterLast('/')}",
                        value = relPath
                    )
                )
            }
        }
    }

    fun triggerShortcutAction(action: String) {
        when (action) {
            SHORTCUT_NEW_CHAT -> newThread()
            SHORTCUT_VOICE_ASK, SHORTCUT_QUICK_TERMINAL -> _uiState.update { it.copy(pendingShortcutAction = action) }
        }
    }

    fun consumeShortcutAction() {
        _uiState.update { it.copy(pendingShortcutAction = null) }
    }

    // --- Chatbox & Settings Permission Controls (Persisted across sessions) ---
    fun setPermissionMode(mode: PermissionMode) {
        var nextPolicy: PermissionPolicy? = null
        _uiState.update {
            val updated = it.policy.copy(mode = mode)
            nextPolicy = updated
            it.copy(policy = updated)
        }
        nextPolicy?.let { container.savePermissionPolicy(it) }
    }

    fun toggleToolCategory(category: ToolCategory) {
        var nextPolicy: PermissionPolicy? = null
        _uiState.update {
            val updated = it.policy.copy(toggles = it.policy.toggles.toggle(category))
            nextPolicy = updated
            it.copy(policy = updated)
        }
        nextPolicy?.let { container.savePermissionPolicy(it) }
    }

    fun setAgentMode(mode: AgentMode) {
        _uiState.update { it.copy(agentMode = mode) }
    }

    fun setExecutionStyle(style: ExecutionStyle) {
        var nextPolicy: PermissionPolicy? = null
        _uiState.update {
            val updated = it.policy.copy(executionStyle = style)
            nextPolicy = updated
            it.copy(policy = updated)
        }
        nextPolicy?.let { container.savePermissionPolicy(it) }
    }

    fun toggleSmartContext() {
        var nextPolicy: PermissionPolicy? = null
        _uiState.update {
            val updated = it.policy.copy(smartContextEnabled = !it.policy.smartContextEnabled)
            nextPolicy = updated
            it.copy(policy = updated)
        }
        nextPolicy?.let { container.savePermissionPolicy(it) }
    }

    fun togglePromptCache() {
        var nextPolicy: PermissionPolicy? = null
        _uiState.update {
            val next = !it.policy.promptCacheEnabled
            val updatedPolicy = it.policy.copy(promptCacheEnabled = next)
            nextPolicy = updatedPolicy
            val updatedLlm = container.currentLlmConfig.copy(promptCacheEnabled = next)
            container.persistLlmConfig(updatedLlm)
            it.copy(
                policy = updatedPolicy,
                llmConfig = it.llmConfig.copy(promptCacheEnabled = next)
            )
        }
        nextPolicy?.let { container.savePermissionPolicy(it) }
    }

    fun setLoraScale(scale: Float) {
        _uiState.update { it.copy(loraScale = scale) }
    }

    fun applyLoraFromUri(uri: Uri) {
        viewModelScope.launch {
            if (!LlamaCppBridge.isModelLoaded()) {
                _uiState.update { it.copy(statusBanner = "Load a base .gguf model first before applying a LoRA adapter.") }
                return@launch
            }
            val scale = _uiState.value.loraScale
            container.modelHub.importLocalLora(uri)
                .onSuccess { file ->
                    val ok = withContext(Dispatchers.IO) { LlamaCppBridge.applyLora(file.absolutePath, scale) }
                    _uiState.update {
                        it.copy(
                            loadedLoraPath = LlamaCppBridge.loadedLoraPath(),
                            statusBanner = if (ok) "Applied LoRA ${file.name} (scale=${"%.2f".format(scale)})" else "Failed to apply LoRA (check base model compatibility)"
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(statusBanner = "LoRA import failed: ${err.message}") }
                }
        }
    }

    fun clearLora() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { LlamaCppBridge.clearLora() }
            _uiState.update { it.copy(loadedLoraPath = "", statusBanner = "LoRA adapter cleared") }
        }
    }

    fun updatePolicy(transform: (PermissionPolicy) -> PermissionPolicy) {
        var nextPolicy: PermissionPolicy? = null
        _uiState.update {
            val updated = transform(it.policy)
            nextPolicy = updated
            it.copy(policy = updated)
        }
        nextPolicy?.let { container.savePermissionPolicy(it) }
        refreshAllState()
    }

    // --- Chat & Graph Execution ---
    fun newThread(projectId: String? = null) {
        runJob?.cancel()
        _streamingState.value = StreamingUiState()
        chatCoordinator.setQuotedMessage(null)
        val nextId = "thread-${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        if (projectId != null) {
            viewModelScope.launch {
                withContext(Dispatchers.IO) { container.setThreadProject(nextId, projectId, createdAtMs = now) }
                refreshAllState()
            }
        }
        _uiState.update {
            it.copy(
                threadId = nextId,
                activeProjectId = projectId,
                messages = emptyList(),
                currentPlan = null,
                pendingApproval = null,
                pendingQuestion = null,
                activeSkillBadge = null,
                activeTurnModelLabel = null,
                contextUsedTokens = 0,
                tokenBreakdown = ContextTokenBreakdown(),
                streamingText = "",
                streamingThinking = "",
                draftingToolName = null,
                thoughtDurationMs = 0L,
                lastPerfSummary = "",
                toolActivity = emptyList(),
                guardrailWarnings = emptyList(),
                multiAgentStatus = emptyMap(),
                threadSnapshots = emptyList(),
                threadArtifacts = emptyList(),
                threadWorktrees = emptyList(),
                activeFocus = "",
                isRunning = false,
                activeNodeLabel = "IDLE"
            )
        }
    }

    fun openThread(record: CheckpointRecord) {
        runJob?.cancel()
        _streamingState.value = StreamingUiState()
        viewModelScope.launch {
            val hydrated = withContext(Dispatchers.IO) {
                container.checkpointStore.getLatestCheckpoint(record.threadId) ?: record
            }
            val metaProj = withContext(Dispatchers.IO) {
                container.listThreadMetadata()[hydrated.threadId]?.projectId
            }
            val st = hydrated.state
            val visibleMsgs = st.messages.filter { m -> m.role != ChatRole.SYSTEM }
            val usedTok = TokenBudgetManager.estimateTokens(visibleMsgs)
            val breakdown = withContext(Dispatchers.IO) {
                chatCoordinator.computeTokenBreakdown(
                    messages = visibleMsgs,
                    policy = _uiState.value.policy,
                    config = _uiState.value.llmConfig,
                    ragDocCount = _uiState.value.ragDocs.size
                )
            }
            _uiState.update {
                it.copy(
                    threadId = hydrated.threadId,
                    activeProjectId = metaProj,
                    messages = visibleMsgs,
                    currentPlan = st.plan,
                    pendingApproval = st.pendingApproval,
                    pendingQuestion = st.pendingQuestion,
                    guardrailWarnings = st.guardrailWarnings,
                    threadSnapshots = st.fileSnapshots.sortedByDescending { snap -> snap.timestampMs },
                    threadArtifacts = (container.artifactManager.listArtifacts(hydrated.threadId) + st.artifacts).distinctBy { a -> a.id },
                    threadWorktrees = st.worktrees,
                    activeFocus = st.activeFocus,
                    activeSkillBadge = null,
                    activeTurnModelLabel = null,
                    lastPerfSummary = "",
                    contextUsedTokens = usedTok,
                    tokenBreakdown = breakdown,
                    streamingText = "",
                    streamingThinking = "",
                    draftingToolName = null,
                    toolActivity = emptyList(),
                    multiAgentStatus = emptyMap(),
                    isRunning = false,
                    activeNodeLabel = st.status.name
                )
            }
        }
    }

    fun attachDocumentUri(uri: Uri, onAttachedPath: (String) -> Unit) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                    }?.takeIf { it.isNotBlank() } ?: "attached_${System.currentTimeMillis()}.txt"
                    val dir = File(container.workspaceDir, "attachments").apply { mkdirs() }
                    val dest = File(dir, name.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                    } ?: error("Cannot open selected document")
                    "attachments/${dest.name}"
                }
            }
            result.onSuccess { rel ->
                refreshAllState()
                _uiState.update { it.copy(statusBanner = "Attached $rel to workspace") }
                onAttachedPath(rel)
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Attach failed: ${err.message}") }
            }
        }
    }

    fun sendMessage(
        prompt: String,
        attachedSkillCommands: List<String> = emptyList(),
        attachedModelTargets: List<SelectableModelTarget> = emptyList(),
        attachedContextPins: List<ComposerContextPin> = emptyList(),
        attachedMedia: List<MediaAttachment> = emptyList()
    ) {
        val rawText = chatCoordinator.composePromptWithQuote(prompt)
        if ((rawText.isEmpty() && attachedSkillCommands.isEmpty() && attachedMedia.isEmpty()) || _uiState.value.isRunning) return
        chatCoordinator.setQuotedMessage(null)

        // 0) Claude Code Instant Zero-LLM Prefixes (`!<shell>` and `#<memory>`)
        if (attachedSkillCommands.isEmpty() && attachedMedia.isEmpty()) {
            when (val instant = com.localagent.app.core.skills.UnifiedRulesAndMemoryEngine.parseInstantPrefix(rawText)) {
                is com.localagent.app.core.skills.InstantComposerPrefix.ShellCommand -> {
                    executeInstantShellPrefix(instant.command)
                    return
                }
                is com.localagent.app.core.skills.InstantComposerPrefix.MemoryNote -> {
                    executeInstantMemoryPrefix(
                        entry = instant.entry,
                        target = instant.target,
                        topic = instant.topic,
                        rawUserText = rawText
                    )
                    return
                }
                null -> Unit
            }
        }

        // 0.5) MCP Prompt slash command (`/mcp:<server>:<prompt> [args]`)
        val mcpSlashMatch = Regex("^/mcp:([a-zA-Z0-9_-]+):([a-zA-Z0-9_-]+)(?:\\s+(.*))?$", RegexOption.IGNORE_CASE)
            .matchEntire(rawText.trim())
        if (mcpSlashMatch != null) {
            val srvId = mcpSlashMatch.groupValues[1]
            val pName = mcpSlashMatch.groupValues[2]
            val arg = mcpSlashMatch.groupValues[3].trim()
            executeMcpPromptSlashCommand(srvId, pName, arg)
            return
        }

        // 1) Resolve multi-skill commands (`/grill-me` + `/plan`, `/compact`, `/btw`, `/fork`, `/effort`, `/theme`, `/swarm`, `/init`, `/clear`, `/output-style`, `/doctor`, `/cost`, `/memory`, `/schedule`)
        val resolvedSkills = container.skillEngine.resolveMultiPrompt(rawText, attachedSkillCommands)
        val rtCmd = resolvedSkills?.runtimeActionCommand
        if (rtCmd != null && rtCmd.startsWith("mcp:", ignoreCase = true)) {
            val parts = rtCmd.split(':')
            if (parts.size >= 3) {
                executeMcpPromptSlashCommand(parts[1], parts[2], resolvedSkills.cleanedUserTask.trim())
                return
            }
        }
        when (rtCmd) {
            "compact" -> {
                compactCurrentThread()
                return
            }
            "clear" -> {
                clearCurrentSessionMessages()
                return
            }
            "init" -> {
                runInitBlueprintCommand(resolvedSkills.cleanedUserTask.trim())
                return
            }
            "output-style" -> {
                handleOutputStyleSlashCommand(resolvedSkills.cleanedUserTask.trim())
                return
            }
            "doctor" -> {
                runDoctorAuditCommand()
                return
            }
            "cost", "usage" -> {
                runSessionCostCommand()
                return
            }
            "memory" -> {
                runMemorySlashCommand(resolvedSkills.cleanedUserTask.trim())
                return
            }
            "schedule" -> {
                runScheduleSlashCommand(resolvedSkills.cleanedUserTask.trim())
                return
            }
            "btw" -> {
                val q = resolvedSkills.cleanedUserTask.trim()
                if (q.isNotBlank()) askSideQuestion(q)
                else _uiState.update { it.copy(statusBanner = "Usage: /btw <your side question>") }
                return
            }
            "fork" -> {
                forkConversation(upToMessageId = null, followUpPrompt = resolvedSkills.cleanedUserTask.trim())
                return
            }
            "effort" -> {
                val arg = resolvedSkills.cleanedUserTask.trim()
                val parsed = com.localagent.app.core.llm.ThinkingEffort.fromToken(arg)
                if (parsed != null) {
                    setThinkingEffort(parsed)
                } else {
                    _uiState.update { it.copy(statusBanner = "Usage: /effort auto | low | medium | high | extra") }
                }
                return
            }
            "theme" -> {
                val arg = resolvedSkills.cleanedUserTask.trim()
                val matchedTheme = container.customThemeManager.listThemes().firstOrNull {
                    it.id.equals(arg, ignoreCase = true) || it.name.equals(arg, ignoreCase = true)
                }
                if (arg.isEmpty()) {
                    val names = container.customThemeManager.listThemes().joinToString(", ") { it.name }
                    _uiState.update { it.copy(statusBanner = "Themes: $names · Use /theme <name or description>") }
                    return
                } else if (matchedTheme != null) {
                    selectThemePreset(matchedTheme.id)
                    return
                }
                // Otherwise fall through so the agent uses `create_theme` to generate the requested custom theme!
            }
            "swarm" -> {
                setAgentMode(AgentMode.MULTI_AGENT)
                val task = resolvedSkills.cleanedUserTask.trim()
                if (task.isEmpty()) {
                    _uiState.update { it.copy(statusBanner = "Swarm Team mode active — describe a task or open the Swarm board.") }
                    return
                }
                // Fall through into Team multi-agent execution with Swarm board instructions
            }
        }

        val s = _uiState.value
        // Evaluate Hooks v3 UserPromptSubmit before starting LLM execution
        val promptHookVerdict = container.hookEngine.evaluateUserPromptSubmit(rawText, s.activeProjectTrusted)
        val userPromptHookInjection = when (promptHookVerdict) {
            is com.localagent.app.core.guardrails.UserPromptHookVerdict.Blocked -> {
                _uiState.update { it.copy(statusBanner = promptHookVerdict.reason) }
                return
            }
            is com.localagent.app.core.guardrails.UserPromptHookVerdict.Allowed -> promptHookVerdict.injectedContext
        }
        val maxCtx = s.llmConfig.contextLength.coerceAtLeast(1024)
        val curUsed = TokenBudgetManager.estimateTokens(s.messages)
        val needsAutoCompact = s.messages.size >= 6 && curUsed > (maxCtx * 0.88).toInt()

        // 2) Extract inline `@model` handles & inline `@file/@browser/@terminal/@url/@memory` pins
        var workingText = resolvedSkills?.cleanedUserTask ?: rawText
        val inlineModels = mutableListOf<SelectableModelTarget>()
        for (target in s.selectableModels) {
            val handleToken = "@${target.mentionHandle}"
            if (workingText.contains(handleToken, ignoreCase = true)) {
                inlineModels.add(target)
                workingText = workingText.replace(handleToken, " ", ignoreCase = true)
            }
        }
        val workspacePaths = s.workspaceEntries.map { it.path }
        val (cleanAfterPins, inlinePins) = ContextPinResolver.extractInlineContextPins(workingText, workspacePaths)

        val finalModels = (attachedModelTargets + inlineModels).distinctBy { it.targetId }
        val finalPins = (attachedContextPins + inlinePins).distinctBy { "${it.type}:${it.value}" }
        val skillChips = resolvedSkills?.skills?.map { "/${it.command}" }.orEmpty()
        val modelChips = finalModels.map { "@${it.shortLabel}" }
        val pinChips = finalPins.map { it.label }
        val allDisplayChips = (skillChips + modelChips + pinChips).distinct()

        val displayUserText = buildString {
            if (cleanAfterPins.isNotBlank()) append(cleanAfterPins)
            else if (rawText.isNotBlank()) append(rawText)
            else if (skillChips.isNotEmpty()) append(skillChips.joinToString(" "))
            else if (attachedMedia.isNotEmpty()) append("Describe and analyze the attached image(s).")
        }.trim()

        val isPlanMode = resolvedSkills?.isPlanMode == true
        val isReadOnlySkill = resolvedSkills?.readOnly == true
        val isPlanningPhase = isPlanMode || resolvedSkills?.isGrillMe == true
        val skillAllowedTools = resolvedSkills?.allowedTools.orEmpty()
        val skillModelHint = resolvedSkills?.preferredModel?.takeIf { it.isNotBlank() }
        val turnPolicy = s.policy.copy(
            planGateActive = isPlanMode,
            readOnlySkillActive = isReadOnlySkill,
            allowedToolNames = skillAllowedTools,
            toolAllowlistEnforced = skillAllowedTools.isNotEmpty()
        )

        // Resolve target LLM config: 1 @model override > Skill model hint / Role Router (Plan vs Act) > Active Model
        val singleOverrideConfig: LlmConfig? = when {
            finalModels.size == 1 -> container.resolveConfigForTarget(finalModels.first(), s.llmConfig)
            finalModels.isEmpty() -> container.resolveRoleConfig(
                isPlanningTurn = isPlanningPhase,
                modelHint = skillModelHint,
                baseConfig = s.llmConfig
            )
            else -> null
        }
        val activeTurnModelLabel = when {
            finalModels.size >= 2 -> "${finalModels.size} models comparing"
            singleOverrideConfig != null -> CloudProviderCatalog.formatFriendlyModelName(singleOverrideConfig.modelName)
            else -> CloudProviderCatalog.formatFriendlyModelName(s.llmConfig.modelName)
        }

        runStartMs = System.currentTimeMillis()
        val userMsg = ChatMessage(
            id = "u-${UUID.randomUUID().toString().take(8)}",
            role = ChatRole.USER,
            content = displayUserText,
            attachedChips = allDisplayChips,
            attachments = attachedMedia
        )
        val priorMessages = _uiState.value.messages
        _uiState.update {
            it.copy(
                messages = it.messages + userMsg,
                isRunning = true,
                activeSkillBadge = skillChips.takeIf { c -> c.isNotEmpty() }?.joinToString(" "),
                activeTurnModelLabel = activeTurnModelLabel,
                pendingApproval = null,
                pendingQuestion = null,
                streamingText = "",
                streamingThinking = "",
                draftingToolName = null,
                thoughtDurationMs = 0L,
                lastPerfSummary = "",
                toolActivity = emptyList(),
                multiAgentStatus = emptyMap(),
                guardrailWarnings = emptyList(),
                activeNodeLabel = when {
                    finalModels.size >= 2 -> "COMPARE"
                    isPlanMode -> "PLAN"
                    else -> "AGENT"
                }
            )
        }

        val startNodeLabel = when {
            finalModels.size >= 2 -> "COMPARE"
            s.agentMode == AgentMode.MULTI_AGENT -> "TEAM"
            isPlanMode -> "PLAN"
            else -> "AGENT"
        }
        _streamingState.value = StreamingUiState(
            isRunning = true,
            activeNodeLabel = startNodeLabel,
            activeTurnModelLabel = _uiState.value.activeTurnModelLabel
        )

        AgentRuntimeService.startOrUpdate(
            getApplication(),
            if (finalModels.size >= 2) "Comparing ${finalModels.size} API models..."
            else skillChips.firstOrNull()?.let { "Running $it..." } ?: "Thinking..."
        )

        runJob = viewModelScope.launch {
            if (needsAutoCompact) {
                withContext(Dispatchers.IO) {
                    container.graphEngine.compactThread(s.threadId, targetTokenBudget = (maxCtx * 0.55).toInt())
                }
                _uiState.update { it.copy(statusBanner = "Auto-compacted older context to keep responses fast") }
            }
            val resolvedPins = if (finalPins.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    container.contextPinResolver.resolvePins(finalPins, turnPolicy, displayUserText)
                }
            } else {
                com.localagent.app.core.llm.ResolvedContextPins("", emptyList())
            }

            val activeProject = s.activeProjectId?.let { pid -> s.projects.firstOrNull { it.id == pid } }
                ?: s.threadMetadata[s.threadId]?.projectId?.let { pid -> s.projects.firstOrNull { it.id == pid } }
            withContext(Dispatchers.IO) {
                if (activeProject != null) {
                    container.setThreadProject(s.threadId, activeProject.id, createdAtMs = runStartMs)
                    container.upsertProject(activeProject.copy(updatedAtMs = runStartMs))
                } else {
                    container.ensureThreadCreatedAt(s.threadId, fallbackMs = runStartMs)
                }
            }
            val projectPrefix = if (activeProject != null) {
                "[Active Project: ${activeProject.name} | Project Folder: ${activeProject.rootPath} — read and write project files inside '${activeProject.rootPath}' unless asked otherwise.]"
            } else ""

            val baseEffective = resolvedSkills?.effectivePrompt ?: displayUserText
            val hookPrefix = userPromptHookInjection.takeIf { it.isNotBlank() }?.let { "[UserPromptSubmit Hook Context]: $it" }.orEmpty()
            val effectivePrompt = listOf(projectPrefix, hookPrefix, resolvedPins.block, baseEffective)
                .filter { it.isNotBlank() }
                .joinToString("\n\n")

            // CASE C: 2+ @model chips -> Parallel Multi-Model Comparison Arena!
            if (finalModels.size >= 2) {
                runParallelModelComparison(
                    threadId = s.threadId,
                    userDisplay = displayUserText,
                    effectivePrompt = effectivePrompt,
                    priorMessages = priorMessages,
                    targets = finalModels,
                    policy = turnPolicy
                )
                return@launch
            }

            // CASE A / B: Standard single-model or 1-@model override full tool-calling AgentGraphEngine
            val flow = if (s.agentMode == AgentMode.MULTI_AGENT && finalModels.isEmpty()) {
                container.multiAgentCoordinator.runTeam(
                    parentThreadId = s.threadId,
                    userPrompt = effectivePrompt,
                    policy = turnPolicy,
                    existingMessages = priorMessages,
                    displayUserContent = displayUserText,
                    attachedChips = allDisplayChips
                )
            } else {
                container.graphEngine.startRun(
                    threadId = s.threadId,
                    userPrompt = effectivePrompt,
                    policy = turnPolicy,
                    agentMode = s.agentMode,
                    existingMessages = priorMessages,
                    llmConfigOverride = singleOverrideConfig,
                    displayUserContent = displayUserText,
                    attachedChips = allDisplayChips,
                    attachments = attachedMedia
                )
            }
            collectGraphEvents(flow)
        }
    }

    private suspend fun runParallelModelComparison(
        threadId: String,
        userDisplay: String,
        effectivePrompt: String,
        priorMessages: List<ChatMessage>,
        targets: List<SelectableModelTarget>,
        policy: PermissionPolicy
    ) {
        try {
            val baseConfig = container.currentLlmConfig
            val reqHistory = priorMessages.takeLast(14) + ChatMessage("cmp-u", ChatRole.USER, effectivePrompt)
            val sysMsg = ChatMessage(
                "cmp-sys",
                ChatRole.SYSTEM,
                "You are AI Assistant Local. Answer concisely, accurately, and in well-structured Markdown."
            )
            val fullReqMsgs = listOf(sysMsg) + reqHistory

            val cloudTargets = targets.filter { it.providerType == ModelProviderType.OPENAI_COMPATIBLE }
            val localTargets = targets.filter { it.providerType != ModelProviderType.OPENAI_COMPATIBLE }

            val cloudVariants = coroutineScope {
                cloudTargets.map { target ->
                    async(Dispatchers.IO) {
                        executeSingleComparisonVariant(target, baseConfig, fullReqMsgs)
                    }
                }.awaitAll()
            }
            val localVariants = localTargets.map { target ->
                withContext(Dispatchers.IO) {
                    executeSingleComparisonVariant(target, baseConfig, fullReqMsgs)
                }
            }

            val byId = (cloudVariants + localVariants).associateBy { it.targetId }
            val orderedVariants = targets.mapNotNull { byId[it.targetId] }
            val bestIdx = orderedVariants.indexOfFirst { !it.isError }.coerceAtLeast(0)
            val chosen = orderedVariants.getOrNull(bestIdx)
            val replyMsg = ChatMessage(
                id = "cmp-${UUID.randomUUID().toString().take(8)}",
                role = ChatRole.ASSISTANT,
                content = chosen?.content ?: "No model returned a response.",
                thinking = chosen?.thinking.orEmpty(),
                perfSummary = chosen?.perfSummary.orEmpty(),
                durationMs = chosen?.durationMs ?: 0L,
                modelLabel = chosen?.modelLabel ?: "Multi-Model",
                modelVariants = orderedVariants,
                selectedVariantIndex = bestIdx
            )

            AgentRuntimeService.finish(getApplication())
            _uiState.update {
                it.copy(
                    messages = it.messages + replyMsg,
                    isRunning = false,
                    activeTurnModelLabel = null,
                    streamingText = "",
                    streamingThinking = "",
                    activeNodeLabel = "READY",
                    statusBanner = "Compared ${orderedVariants.size} models — tap tabs to switch or Keep Answer"
                )
            }
            // Persist into thread checkpoint so comparison history survives app restart
            val latest = container.checkpointStore.getLatestCheckpoint(threadId)
            val updatedMsgs = _uiState.value.messages
            val nextState = (latest?.state ?: AgentGraphState(threadId = threadId, traceId = "cmp-${UUID.randomUUID().toString().take(8)}", userPrompt = userDisplay, policy = policy)).copy(
                userPrompt = userDisplay,
                messages = updatedMsgs,
                finalAnswer = replyMsg.content,
                status = GraphRunStatus.COMPLETED,
                currentNode = GraphNodeName.END,
                updatedAtMs = System.currentTimeMillis()
            )
            container.checkpointStore.saveCheckpoint(
                CheckpointRecord(
                    threadId = threadId,
                    checkpointId = "cp-${UUID.randomUUID().toString().take(10)}",
                    parentCheckpointId = latest?.checkpointId,
                    state = nextState,
                    status = GraphRunStatus.COMPLETED
                )
            )
            refreshAllState()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AgentRuntimeService.finish(getApplication())
            _uiState.update {
                it.copy(
                    isRunning = false,
                    activeTurnModelLabel = null,
                    activeNodeLabel = "ERROR",
                    statusBanner = "Comparison failed: ${t.message}"
                )
            }
        }
    }

    private suspend fun executeSingleComparisonVariant(
        target: SelectableModelTarget,
        baseConfig: LlmConfig,
        messages: List<ChatMessage>
    ): ModelComparisonVariant {
        val cfg = container.resolveConfigForTarget(target, baseConfig)
        val client = container.clientForConfig(cfg, allowFailover = false)
        val healthKey = container.providerHealthTracker.keyFor(cfg)
        val start = System.currentTimeMillis()
        return try {
            val resp = client.generate(LlmRequest(messages = messages, tools = emptyList(), config = cfg))
            val ms = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            container.providerHealthTracker.recordSuccess(healthKey, ms, resp.promptTokens + resp.completionTokens)
            val tps = if (resp.tokensPerSec > 0.0) "${String.format(java.util.Locale.US, "%.1f", resp.tokensPerSec)} tok/s"
            else if (resp.completionTokens > 0) "${String.format(java.util.Locale.US, "%.1f", resp.completionTokens * 1000.0 / ms)} tok/s"
            else ""
            ModelComparisonVariant(
                targetId = target.targetId,
                modelLabel = target.shortLabel,
                providerBadge = target.providerBadge,
                content = resp.content.ifBlank { "(Empty response)" },
                thinking = resp.thinking,
                perfSummary = tps,
                durationMs = ms,
                isError = false
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            val ms = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            if (com.localagent.app.core.llm.FailoverLlmClient.isRateLimitError(err)) {
                val retrySec = com.localagent.app.core.llm.ProviderHealthTracker.parseRetryAfterSeconds(err.message)
                container.providerHealthTracker.recordRateLimit(healthKey, retrySec)
            }
            ModelComparisonVariant(
                targetId = target.targetId,
                modelLabel = target.shortLabel,
                providerBadge = target.providerBadge,
                content = "Error: ${err.message ?: err::class.java.simpleName}",
                durationMs = ms,
                isError = true
            )
        }
    }

    fun selectComparisonVariant(messageId: String, variantIndex: Int) {
        var persistedMessages: List<ChatMessage>? = null
        var chosenContent: String? = null
        var tid = ""
        _uiState.update { state ->
            tid = state.threadId
            val updated = state.messages.map { m ->
                if (m.id == messageId && variantIndex in m.modelVariants.indices) {
                    val chosen = m.modelVariants[variantIndex]
                    chosenContent = chosen.content
                    m.copy(
                        selectedVariantIndex = variantIndex,
                        content = chosen.content,
                        thinking = chosen.thinking,
                        perfSummary = chosen.perfSummary,
                        durationMs = chosen.durationMs,
                        modelLabel = chosen.modelLabel
                    )
                } else m
            }
            persistedMessages = updated
            state.copy(
                messages = updated,
                statusBanner = "Kept answer from ${updated.firstOrNull { it.id == messageId }?.modelLabel.orEmpty()}"
            )
        }
        val toSave = persistedMessages
        if (tid.isNotBlank() && toSave != null) {
            viewModelScope.launch(Dispatchers.IO) {
                val latest = container.checkpointStore.getLatestCheckpoint(tid)
                if (latest != null) {
                    val mergedMessages = latest.state.messages.map { existing ->
                        toSave.firstOrNull { it.id == existing.id } ?: existing
                    }
                    val nextState = latest.state.copy(
                        messages = mergedMessages,
                        finalAnswer = chosenContent ?: latest.state.finalAnswer,
                        activeLlmConfigOverride = latest.state.activeLlmConfigOverride?.withoutSecrets(),
                        updatedAtMs = System.currentTimeMillis()
                    )
                    container.checkpointStore.saveCheckpoint(
                        CheckpointRecord(
                            threadId = tid,
                            checkpointId = "cp-${UUID.randomUUID().toString().take(10)}",
                            parentCheckpointId = latest.checkpointId,
                            state = nextState,
                            status = latest.status
                        )
                    )
                }
            }
        }
    }

    fun proceedWithCurrentPlan() {
        val plan = _uiState.value.currentPlan ?: return
        _uiState.update {
            it.copy(
                currentPlan = plan.copy(awaitingApproval = false),
                policy = it.policy.copy(planGateActive = false)
            )
        }
        sendMessage("Proceed with the approved plan step-by-step.")
    }

    fun compactCurrentThread() {
        val tid = _uiState.value.threadId
        val beforeCount = _uiState.value.messages.size
        viewModelScope.launch {
            val compacted = withContext(Dispatchers.IO) { container.graphEngine.compactThread(tid) }
            if (compacted == null) {
                _uiState.update { it.copy(statusBanner = "Nothing to compact in this conversation yet.") }
                return@launch
            }
            val visible = compacted.messages.filter { it.role != ChatRole.SYSTEM }
            _uiState.update {
                it.copy(
                    messages = visible,
                    statusBanner = "Compacted conversation ($beforeCount -> ${visible.size} messages)"
                )
            }
            refreshAllState()
        }
    }

    // --- Conversation Management, Rewind & File Rollback ---
    fun getRollbackFilesForMessage(messageId: String): List<String> =
        container.graphEngine.getRollbackFilesFromMessage(_uiState.value.threadId, messageId)

    fun rewindToMessage(
        messageId: String,
        restoreFiles: Boolean,
        onRemovedPrompt: ((String) -> Unit)? = null
    ) {
        if (_uiState.value.isRunning) stopRun()
        val tid = _uiState.value.threadId
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                container.graphEngine.rewindToMessage(tid, messageId, restoreFiles = restoreFiles)
            }
            if (result == null) {
                val cur = _uiState.value.messages
                val idx = cur.indexOfFirst { it.id == messageId }
                if (idx >= 0) {
                    val cut = if (cur[idx].role == ChatRole.USER) idx else cur.take(idx).indexOfLast { it.role == ChatRole.USER }.coerceAtLeast(0)
                    val removedPrompt = cur.drop(cut).firstOrNull { it.role == ChatRole.USER }?.content
                    _uiState.update { it.copy(messages = cur.take(cut), statusBanner = "Rewound conversation") }
                    if (!removedPrompt.isNullOrBlank()) onRemovedPrompt?.invoke(removedPrompt)
                }
                return@launch
            }
            val restoredNote = if (result.restoredFiles.isNotEmpty()) {
                " · Restored ${result.restoredFiles.size} file(s): ${result.restoredFiles.joinToString(", ")}"
            } else ""
            val warningNote = if (result.warnings.isNotEmpty()) {
                " · Warning: ${result.warnings.joinToString("; ")}"
            } else ""
            _streamingState.value = StreamingUiState(activeNodeLabel = "READY")
            _uiState.update {
                it.copy(
                    messages = result.newState.messages.filter { m -> m.role != ChatRole.SYSTEM },
                    currentPlan = result.newState.plan,
                    pendingApproval = null,
                    pendingQuestion = null,
                    streamingText = "",
                    streamingThinking = "",
                    draftingToolName = null,
                    activeNodeLabel = "READY",
                    statusBanner = "Rewound conversation$restoredNote$warningNote"
                )
            }
            refreshAllState()
            if (!result.removedPrompt.isNullOrBlank()) {
                onRemovedPrompt?.invoke(result.removedPrompt)
            }
        }
    }

    fun undoLastTurn(restoreFiles: Boolean = true) {
        val lastUser = _uiState.value.messages.lastOrNull { it.role == ChatRole.USER } ?: return
        rewindToMessage(lastUser.id, restoreFiles = restoreFiles)
    }

    fun retryFromMessage(messageId: String) {
        if (_uiState.value.isRunning) stopRun()
        rewindToMessage(messageId, restoreFiles = false) { removed ->
            if (removed.isNotBlank()) sendMessage(removed)
        }
    }

    fun renameThread(threadId: String, newTitle: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { container.renameThread(threadId, newTitle) }
            refreshAllState()
            _uiState.update { it.copy(statusBanner = "Renamed chat") }
        }
    }

    fun togglePinThread(threadId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { container.togglePinThread(threadId) }
            refreshAllState()
        }
    }

    fun toggleArchiveThread(threadId: String) {
        viewModelScope.launch {
            val archived = withContext(Dispatchers.IO) { container.toggleArchiveThread(threadId) }
            refreshAllState()
            _uiState.update { it.copy(statusBanner = if (archived) "Archived conversation" else "Restored conversation from archive") }
        }
    }

    fun assignThreadToProject(threadId: String, projectId: String?) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { container.setThreadProject(threadId, projectId) }
            if (_uiState.value.threadId == threadId) {
                _uiState.update { it.copy(activeProjectId = projectId) }
            }
            refreshAllState()
            val projName = projectId?.let { pid -> _uiState.value.projects.firstOrNull { it.id == pid }?.name }
            _uiState.update {
                it.copy(statusBanner = if (projName != null) "Moved to project \"$projName\"" else "Moved out of project")
            }
        }
    }

    fun createWorkspaceProject(rawName: String, startChatInProject: Boolean = true) {
        val cleanName = rawName.trim()
        if (cleanName.isEmpty()) return
        viewModelScope.launch {
            val created = withContext(Dispatchers.IO) {
                val baseSlug = cleanName.lowercase()
                    .replace(Regex("[^a-z0-9]+"), "-")
                    .trim('-')
                    .ifBlank { "project" }
                var slug = baseSlug
                var idx = 2
                while (File(container.workspaceDir, "projects/$slug").exists() &&
                    container.listProjects().any { it.rootPath == "projects/$slug" }
                ) {
                    slug = "$baseSlug-$idx"
                    idx++
                }
                val relPath = "projects/$slug"
                File(container.workspaceDir, relPath).mkdirs()
                val now = System.currentTimeMillis()
                val proj = ProjectFolder(
                    id = "proj-${UUID.randomUUID().toString().take(8)}",
                    name = cleanName,
                    rootPath = relPath,
                    isSaf = false,
                    createdAtMs = now,
                    updatedAtMs = now
                )
                container.upsertProject(proj)
                proj
            }
            if (startChatInProject) {
                newThread(projectId = created.id)
            } else {
                _uiState.update { it.copy(activeProjectId = created.id) }
            }
            refreshAllState()
            _uiState.update { it.copy(statusBanner = "Created project \"${created.name}\" (${created.rootPath})") }
        }
    }

    fun createSafProject(treeUri: Uri, startChatInProject: Boolean = true) {
        viewModelScope.launch {
            val created = withContext(Dispatchers.IO) {
                container.fileAccessManager.addSafGrant(treeUri)
                val uriStr = treeUri.toString()
                val safPath = com.localagent.app.core.tools.FileAccessManager.buildSafPath(uriStr)
                val existing = container.listProjects().firstOrNull { it.rootPath == safPath }
                if (existing != null) {
                    val bumped = existing.copy(updatedAtMs = System.currentTimeMillis())
                    container.upsertProject(bumped)
                    bumped
                } else {
                    val grantName = container.fileAccessManager.listSafGrants()
                        .firstOrNull { it.uriString == uriStr }
                        ?.displayName
                        ?.takeIf { it.isNotBlank() }
                        ?: treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')
                        ?: "Device Folder"
                    val now = System.currentTimeMillis()
                    val proj = ProjectFolder(
                        id = "proj-${UUID.randomUUID().toString().take(8)}",
                        name = grantName,
                        rootPath = safPath,
                        isSaf = true,
                        createdAtMs = now,
                        updatedAtMs = now
                    )
                    container.upsertProject(proj)
                    proj
                }
            }
            if (startChatInProject) {
                newThread(projectId = created.id)
            } else {
                _uiState.update { it.copy(activeProjectId = created.id) }
            }
            refreshAllState()
            _uiState.update { it.copy(statusBanner = "Opened folder project \"${created.name}\"") }
        }
    }

    fun renameProject(projectId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { container.renameProject(projectId, clean) }
            refreshAllState()
            _uiState.update { it.copy(statusBanner = "Renamed project to \"$clean\"") }
        }
    }

    fun deleteProject(projectId: String) {
        val proj = _uiState.value.projects.firstOrNull { it.id == projectId } ?: return
        queueDeferredDelete(
            DeferredDeleteTask.Project(
                id = "undo-${UUID.randomUUID().toString().take(8)}",
                label = "Removed project \"${proj.name}\"",
                projectId = projectId
            )
        )
    }

    fun deleteThread(threadId: String, displayTitle: String = "") {
        val label = displayTitle.takeIf { it.isNotBlank() }
            ?: _uiState.value.threadMetadata[threadId]?.customTitle?.takeIf { it.isNotBlank() }
            ?: _uiState.value.allThreads.firstOrNull { it.threadId == threadId }?.state?.userPrompt?.take(36)
            ?: "conversation"
        val isCurrent = _uiState.value.threadId == threadId
        queueDeferredDelete(
            DeferredDeleteTask.Thread(
                id = "undo-${UUID.randomUUID().toString().take(8)}",
                label = "Deleted \"$label\"",
                threadId = threadId,
                wasActive = isCurrent
            )
        )
    }

    private fun queueDeferredDelete(task: DeferredDeleteTask) {
        // Commit any previous pending delete before queuing the new one so nothing is lost
        commitPendingDeleteNow()
        pendingDeleteTask = task
        when (task) {
            is DeferredDeleteTask.Thread -> {
                pendingHiddenThreadIds.add(task.threadId)
                _uiState.update {
                    it.copy(
                        allThreads = it.allThreads.filterNot { cp -> cp.threadId == task.threadId },
                        resumableThreads = it.resumableThreads.filterNot { cp -> cp.threadId == task.threadId },
                        pendingUndo = UndoableDeleteBanner(task.id, task.label)
                    )
                }
                if (task.wasActive) newThread(projectId = _uiState.value.activeProjectId)
            }
            is DeferredDeleteTask.Project -> {
                pendingHiddenProjectIds.add(task.projectId)
                _uiState.update {
                    it.copy(
                        projects = it.projects.filterNot { p -> p.id == task.projectId },
                        activeProjectId = it.activeProjectId?.takeIf { pid -> pid != task.projectId },
                        pendingUndo = UndoableDeleteBanner(task.id, task.label)
                    )
                }
            }
            is DeferredDeleteTask.Note -> {
                pendingHiddenNoteIds.add(task.noteId)
                _uiState.update {
                    it.copy(
                        notes = it.notes.filterNot { n -> n.id == task.noteId },
                        pendingUndo = UndoableDeleteBanner(task.id, task.label)
                    )
                }
            }
            is DeferredDeleteTask.Task -> {
                pendingHiddenTaskIds.add(task.taskId)
                _uiState.update {
                    it.copy(
                        tasks = it.tasks.filterNot { t -> t.id == task.taskId },
                        pendingUndo = UndoableDeleteBanner(task.id, task.label)
                    )
                }
            }
            is DeferredDeleteTask.RagDoc -> {
                pendingHiddenRagDocIds.add(task.docId)
                _uiState.update {
                    it.copy(
                        ragDocs = it.ragDocs.filterNot { d -> d.docId == task.docId },
                        pendingUndo = UndoableDeleteBanner(task.id, task.label)
                    )
                }
            }
        }
        undoCommitJob?.cancel()
        undoCommitJob = viewModelScope.launch {
            delay(6_000L)
            commitPendingDeleteNow(expectedUndoId = task.id)
        }
    }

    fun undoPendingDelete(expectedUndoId: String? = null) {
        val task = pendingDeleteTask ?: return
        if (expectedUndoId != null && task.id != expectedUndoId) return
        undoCommitJob?.cancel()
        undoCommitJob = null
        pendingDeleteTask = null
        when (task) {
            is DeferredDeleteTask.Thread -> pendingHiddenThreadIds.remove(task.threadId)
            is DeferredDeleteTask.Project -> pendingHiddenProjectIds.remove(task.projectId)
            is DeferredDeleteTask.Note -> pendingHiddenNoteIds.remove(task.noteId)
            is DeferredDeleteTask.Task -> pendingHiddenTaskIds.remove(task.taskId)
            is DeferredDeleteTask.RagDoc -> pendingHiddenRagDocIds.remove(task.docId)
        }
        _uiState.update { it.copy(pendingUndo = null) }
        refreshAllState()
        if (task is DeferredDeleteTask.Thread && task.wasActive) {
            viewModelScope.launch {
                val restored = withContext(Dispatchers.IO) {
                    container.checkpointStore.getLatestCheckpoint(task.threadId)
                }
                if (restored != null) openThread(restored)
            }
        }
    }

    fun commitPendingDeleteNow(expectedUndoId: String? = null) {
        val task = pendingDeleteTask ?: return
        if (expectedUndoId != null && task.id != expectedUndoId) return
        undoCommitJob?.cancel()
        undoCommitJob = null
        pendingDeleteTask = null
        _uiState.update { it.copy(pendingUndo = null) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { executeDeleteTask(task) }
            clearHiddenIdFor(task)
            refreshAllState()
        }
    }

    private fun flushPendingDeleteBlocking() {
        val task = pendingDeleteTask ?: return
        undoCommitJob?.cancel()
        undoCommitJob = null
        pendingDeleteTask = null
        runCatching { executeDeleteTask(task) }
        clearHiddenIdFor(task)
    }

    private fun executeDeleteTask(task: DeferredDeleteTask) {
        when (task) {
            is DeferredDeleteTask.Thread -> {
                container.graphEngine.deleteThread(task.threadId)
                container.deleteThreadMetadata(task.threadId)
            }
            is DeferredDeleteTask.Project -> container.deleteProject(task.projectId)
            is DeferredDeleteTask.Note -> workspaceLabCoordinator.deleteNote(task.noteId)
            is DeferredDeleteTask.Task -> workspaceLabCoordinator.deleteTask(task.taskId)
            is DeferredDeleteTask.RagDoc -> container.ragEngine.deleteDocument(task.docId)
        }
    }

    private fun clearHiddenIdFor(task: DeferredDeleteTask) {
        when (task) {
            is DeferredDeleteTask.Thread -> pendingHiddenThreadIds.remove(task.threadId)
            is DeferredDeleteTask.Project -> pendingHiddenProjectIds.remove(task.projectId)
            is DeferredDeleteTask.Note -> pendingHiddenNoteIds.remove(task.noteId)
            is DeferredDeleteTask.Task -> pendingHiddenTaskIds.remove(task.taskId)
            is DeferredDeleteTask.RagDoc -> pendingHiddenRagDocIds.remove(task.docId)
        }
    }

    fun exportThreadMarkdown(threadId: String = _uiState.value.threadId): String {
        val metaTitle = container.listThreadMetadata()[threadId]?.customTitle.orEmpty()
        val msgs = if (threadId == _uiState.value.threadId) {
            _uiState.value.messages
        } else {
            container.graphEngine.getLatestState(threadId)?.messages.orEmpty()
        }
        val title = metaTitle.ifBlank {
            msgs.firstOrNull { it.role == ChatRole.USER }?.content?.take(60) ?: "AI Assistant Local Chat"
        }
        return com.localagent.app.core.graph.AgentGraphEngine.exportMessagesAsMarkdown(title, msgs)
    }

    fun copyThreadAsMarkdown(threadId: String = _uiState.value.threadId) {
        val md = exportThreadMarkdown(threadId)
        ClipboardFormatter.copyFormattedMarkdown(getApplication(), "Chat Transcript", md)
        _uiState.update { it.copy(statusBanner = "Copied formatted conversation to clipboard") }
    }

    fun shareThreadAsMarkdown(threadId: String = _uiState.value.threadId) {
        val md = exportThreadMarkdown(threadId)
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "AI Assistant Local Conversation")
                putExtra(Intent.EXTRA_TEXT, md)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, "Share conversation").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            getApplication<Application>().startActivity(chooser)
        }
    }

    fun quickConnectApiKey(rawKey: String, overridePresetId: String? = null, customLabel: String? = null) {
        val key = rawKey.trim()
        if (key.isBlank()) return
        val profile = container.connectApiKeyProfile(key, overridePresetId, customLabel)
        if (profile == null) {
            _uiState.update { it.copy(statusBanner = "Unrecognized key prefix — pick a provider chip below.") }
            return
        }
        val preset = CloudProviderCatalog.byId(profile.presetId)
        saveCloudProfile(profile, activate = true)
        viewModelScope.launch {
            _uiState.update { it.copy(quickConnecting = true, cloudTestStatus = "Connecting to ${profile.friendlyAccountName(preset)} (${profile.modelName})...") }
            val res = container.openAiCompatibleClient.testEndpoint(profile.baseUrl, profile.apiKey, profile.modelName)
            res.onSuccess { okMsg ->
                _uiState.update {
                    it.copy(
                        quickConnecting = false,
                        cloudTestStatus = "OK: $okMsg",
                        statusBanner = "Connected: ${profile.friendlyAccountName(preset)} · ${profile.modelName}"
                    )
                }
                refreshAllState()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        quickConnecting = false,
                        cloudTestStatus = "Saved key, ping warning: ${err.message}",
                        statusBanner = "Saved ${profile.friendlyAccountName(preset)} key (${err.message?.take(80)})"
                    )
                }
                refreshAllState()
            }
        }
    }

    fun activateModelTarget(target: SelectableModelTarget) {
        when (target.providerType) {
            ModelProviderType.OPENAI_COMPATIBLE -> {
                val prof = container.listSavedCloudProfiles().firstOrNull { it.effectiveId() == target.profileId } ?: return
                val updated = prof.copy(
                    modelName = target.modelName,
                    pinnedModels = (listOf(target.modelName) + prof.pinnedModels).distinct()
                )
                saveCloudProfile(updated, activate = true)
            }
            ModelProviderType.LOCAL_GGUF -> {
                target.localGguf?.let { loadGgufModel(it) }
            }
            ModelProviderType.MOCK -> {
                updateLlmConfig(_uiState.value.llmConfig.copy(providerType = ModelProviderType.MOCK))
            }
        }
    }

    fun togglePinModelOnProfile(profileId: String, modelName: String) {
        container.togglePinnedCloudModel(profileId, modelName)
        refreshAllState()
    }

    fun deleteCloudProfile(profileId: String) {
        container.deleteCloudProfile(profileId)
        refreshAllState()
        _uiState.update { it.copy(statusBanner = "Removed saved API key profile") }
    }

    fun updateRoleRouting(transform: (ModelRoleRoutingConfig) -> ModelRoleRoutingConfig) {
        val next = transform(container.loadRoleRoutingConfig())
        container.saveRoleRoutingConfig(next)
        _uiState.update {
            it.copy(
                roleRouting = next,
                statusBanner = "Updated Plan / Act / Subagent model routing"
            )
        }
    }

    fun setThinkingEffort(effort: com.localagent.app.core.llm.ThinkingEffort) {
        val nextCfg = container.currentLlmConfig.copy(thinkingEffort = effort)
        container.persistLlmConfig(nextCfg)
        _uiState.update {
            it.copy(
                llmConfig = nextCfg,
                statusBanner = "Thinking effort set to ${effort.label}" +
                    if (effort.apiValue.isNotBlank()) " (${effort.apiValue})" else ""
            )
        }
    }

    fun toggleOrchestratorMode(enabled: Boolean) {
        val targets = _uiState.value.selectableModels
        val cur = container.loadRoleRoutingConfig()
        val next = if (enabled) {
            val cloudTargets = targets.filter { it.providerType == ModelProviderType.OPENAI_COMPATIBLE }
            val planner = cur.planningTargetId.takeIf { id -> targets.any { it.targetId == id } }
                ?: cloudTargets.firstOrNull {
                    val m = it.modelName.lowercase()
                    m.contains("pro") || m.contains("opus") || m.contains("sonnet") || m.contains("r1") || m.contains("reasoner")
                }?.targetId
                ?: targets.firstOrNull()?.targetId.orEmpty()
            val executor = cur.executionTargetId.takeIf { id -> targets.any { it.targetId == id } }
                ?: cloudTargets.firstOrNull {
                    val m = it.modelName.lowercase()
                    it.targetId != planner && (m.contains("flash") || m.contains("lite") || m.contains("haiku") || m.contains("mini") || m.contains("instant"))
                }?.targetId
                ?: targets.firstOrNull { it.targetId != planner }?.targetId
                ?: planner
            cur.copy(
                orchestratorEnabled = true,
                planningTargetId = planner,
                executionTargetId = executor,
                subagentTargetId = cur.subagentTargetId.ifBlank { executor },
                criticTargetId = cur.criticTargetId.ifBlank { planner }
            )
        } else {
            cur.copy(orchestratorEnabled = false)
        }
        container.saveRoleRoutingConfig(next)
        _uiState.update {
            it.copy(
                roleRouting = next,
                statusBanner = if (enabled) "Orchestrator active (Planner + fast Executor)" else "Orchestrator paused (using active model)"
            )
        }
    }

    fun stopRun() {
        val snap = _uiState.value
        val streamSnap = _streamingState.value
        val partialText = streamSnap.streamingText.ifEmpty { snap.streamingText }
        val partialThink = streamSnap.streamingThinking.ifEmpty { snap.streamingThinking }
        runJob?.cancel()
        LlamaCppBridge.cancel()
        AgentRuntimeService.finish(getApplication())

        _streamingState.value = StreamingUiState(activeNodeLabel = "STOPPED")
        viewModelScope.launch {
            val stoppedState = withContext(Dispatchers.IO) {
                container.graphEngine.markThreadStopped(
                    threadId = snap.threadId,
                    partialAssistantText = partialText,
                    partialThinking = partialThink,
                    modelLabel = snap.activeTurnModelLabel.orEmpty()
                )
            }
            val nextMessages = stoppedState?.messages?.filter { it.role != ChatRole.SYSTEM } ?: run {
                val trimmed = partialText.trimEnd()
                val trimmedThink = partialThink.trim()
                if (trimmed.isNotEmpty() || trimmedThink.isNotEmpty()) {
                    snap.messages + ChatMessage(
                        id = "msg-stop-${UUID.randomUUID().toString().take(8)}",
                        role = ChatRole.ASSISTANT,
                        content = if (trimmed.isNotEmpty()) "$trimmed\n\n*(stopped)*" else "*(stopped)*",
                        thinking = trimmedThink,
                        modelLabel = snap.activeTurnModelLabel.orEmpty()
                    )
                } else snap.messages
            }
            _uiState.update {
                it.copy(
                    messages = nextMessages,
                    isRunning = false,
                    pendingApproval = null,
                    streamingText = "",
                    streamingThinking = "",
                    draftingToolName = null,
                    activeNodeLabel = "STOPPED",
                    statusBanner = if (partialText.isNotBlank()) "Stopped — partial response preserved" else "Stopped"
                )
            }
            refreshAllState()
        }
    }

    fun submitApproval(decision: ApprovalDecision) {
        val s = _uiState.value
        val pending = s.pendingApproval ?: return
        _streamingState.value = StreamingUiState(isRunning = true, activeNodeLabel = "RESUME", activeTurnModelLabel = s.activeTurnModelLabel)
        _uiState.update {
            it.copy(
                pendingApproval = null,
                isRunning = true,
                streamingText = "",
                streamingThinking = "",
                draftingToolName = null,
                activeNodeLabel = "RESUME"
            )
        }
        AgentRuntimeService.startOrUpdate(getApplication(), "Resuming approved action...")
        runJob = viewModelScope.launch {
            val latestParent = withContext(Dispatchers.IO) { container.graphEngine.getLatestState(pending.threadId) }
            val flow = if (latestParent?.pendingTeamSession != null) {
                container.multiAgentCoordinator.resumeTeamApproval(
                    parentThreadId = pending.threadId,
                    approvalDecision = decision,
                    actorId = s.policy.ownerActorId
                )
            } else {
                container.graphEngine.resumeRun(
                    threadId = pending.threadId,
                    approvalDecision = decision,
                    actorId = s.policy.ownerActorId,
                    currentPolicyOverride = s.policy
                )
            }
            collectGraphEvents(flow)
        }
    }

    fun resumeThread(record: CheckpointRecord) {
        viewModelScope.launch {
            val hydrated = withContext(Dispatchers.IO) {
                container.checkpointStore.getLatestCheckpoint(record.threadId) ?: record
            }
            val st = hydrated.state
            _uiState.update {
                it.copy(
                    threadId = hydrated.threadId,
                    messages = st.messages.filter { m -> m.role != ChatRole.SYSTEM },
                    currentPlan = st.plan,
                    pendingApproval = st.pendingApproval,
                    pendingQuestion = st.pendingQuestion,
                    guardrailWarnings = st.guardrailWarnings,
                    threadSnapshots = st.fileSnapshots.sortedByDescending { snap -> snap.timestampMs },
                    statusBanner = "Restored checkpoint (${st.status.name})"
                )
            }
            if (st.status == GraphRunStatus.RUNNING) {
                _streamingState.value = StreamingUiState(isRunning = true, activeNodeLabel = "RESUME")
                runJob = viewModelScope.launch {
                    collectGraphEvents(
                        container.graphEngine.resumeRun(
                            threadId = hydrated.threadId,
                            approvalDecision = null,
                            actorId = st.policy.ownerActorId,
                            currentPolicyOverride = _uiState.value.policy
                        )
                    )
                }
            }
        }
    }

    private suspend fun collectGraphEvents(flow: Flow<GraphStreamEvent>) {
        try {
            flow.collect { ev ->
                when (ev) {
                    is GraphStreamEvent.NodeEntered -> {
                        _streamingState.update { it.copy(activeNodeLabel = ev.node.name) }
                        _uiState.update { it.copy(activeNodeLabel = ev.node.name) }
                    }
                    is GraphStreamEvent.PlanUpdated -> _uiState.update { it.copy(currentPlan = ev.plan) }
                    is GraphStreamEvent.AssistantMessage -> {
                        val hasVisibleOrTools = ev.message.content.isNotBlank() ||
                            ev.message.thinking.isNotBlank() ||
                            ev.message.toolCalls.isNotEmpty()
                        val elapsed = if (runStartMs > 0L) System.currentTimeMillis() - runStartMs else _streamingState.value.thoughtDurationMs
                        _streamingState.update {
                            it.copy(streamingText = "", streamingThinking = "", draftingToolName = null, thoughtDurationMs = elapsed)
                        }
                        _uiState.update {
                            it.copy(
                                messages = if (hasVisibleOrTools) it.messages + ev.message else it.messages,
                                streamingText = "",
                                streamingThinking = "",
                                draftingToolName = null,
                                thoughtDurationMs = elapsed
                            )
                        }
                    }
                    is GraphStreamEvent.ToolMessageRecorded -> {
                        _uiState.update { it.copy(messages = it.messages + ev.message) }
                    }
                    // Wave 2 Perf: Hot-path token & thinking deltas mutate ONLY _streamingState (zero root MainUiState recomposition!)
                    is GraphStreamEvent.TokenDelta -> _streamingState.update {
                        it.copy(streamingText = it.streamingText + ev.delta)
                    }
                    is GraphStreamEvent.ThinkingDelta -> _streamingState.update {
                        it.copy(streamingThinking = it.streamingThinking + ev.delta)
                    }
                    is GraphStreamEvent.ToolCallDrafting -> _streamingState.update {
                        it.copy(draftingToolName = ev.toolName ?: "tool")
                    }
                    is GraphStreamEvent.QuestionAsked -> _uiState.update {
                        it.copy(pendingQuestion = ev.question)
                    }
                    is GraphStreamEvent.FocusUpdated -> {
                        _streamingState.update { it.copy(activeFocus = ev.focus) }
                        _uiState.update { it.copy(activeFocus = ev.focus) }
                    }
                    is GraphStreamEvent.ArtifactSaved -> _uiState.update { cur ->
                        cur.copy(threadArtifacts = listOf(ev.artifact) + cur.threadArtifacts.filterNot { it.id == ev.artifact.id })
                    }
                    is GraphStreamEvent.WorktreeUpdated -> _uiState.update { cur ->
                        cur.copy(threadWorktrees = listOf(ev.worktree) + cur.threadWorktrees.filterNot { it.worktreeId == ev.worktree.worktreeId })
                    }
                    is GraphStreamEvent.ToolStarted -> {
                        AgentRuntimeService.startOrUpdate(getApplication(), "Running ${ev.request.name}...")
                        _streamingState.update { it.copy(draftingToolName = ev.request.name) }
                        _uiState.update {
                            it.copy(
                                draftingToolName = ev.request.name,
                                toolActivity = it.toolActivity + ToolActivityItem(ev.request.id, ev.request.name, "RUNNING", ev.request.argumentsJson.take(90))
                            )
                        }
                    }
                    is GraphStreamEvent.ToolFinished -> {
                        _streamingState.update { it.copy(draftingToolName = null) }
                        _uiState.update { state ->
                            val updated = state.toolActivity.map { item ->
                                if (item.id == ev.result.toolCallId) {
                                    item.copy(
                                        status = if (ev.result.success) "OK ${ev.result.latencyMs}ms" else "ERR",
                                        preview = (if (ev.result.success) ev.result.output else ev.result.errorMessage.orEmpty()).take(140)
                                    )
                                } else item
                            }
                            state.copy(toolActivity = updated, draftingToolName = null)
                        }
                    }
                    is GraphStreamEvent.ApprovalRequired -> {
                        AgentRuntimeService.startOrUpdate(getApplication(), "Approval needed: ${ev.approval.toolCall.name}")
                        AgentRuntimeService.notifyNeedsYou(
                            context = getApplication(),
                            title = "Approval required · ${ev.approval.category.label}",
                            detail = "${ev.approval.toolCall.name}: ${ev.approval.reason}",
                            redactLockScreen = _uiState.value.studioPrefs.redactLockScreenNotifications
                        )
                        _streamingState.update { it.copy(isRunning = false, draftingToolName = null, activeNodeLabel = "HITL_PAUSE") }
                        _uiState.update {
                            it.copy(
                                pendingApproval = ev.approval,
                                isRunning = false,
                                draftingToolName = null,
                                activeNodeLabel = "HITL_PAUSE"
                            )
                        }
                    }
                    is GraphStreamEvent.GuardrailWarning -> _uiState.update {
                        it.copy(guardrailWarnings = it.guardrailWarnings + ev.message)
                    }
                    is GraphStreamEvent.HarnessTelemetryNotice -> _uiState.update {
                        it.copy(statusBanner = ev.message)
                    }
                    is GraphStreamEvent.SpanRecorded -> {
                        val perfText = if (ev.span.name == "agent_llm") {
                            val tps = ev.span.attributes["tokens_per_sec"]?.toDoubleOrNull() ?: 0.0
                            val prefillMs = ev.span.attributes["prefill_ms"]?.toLongOrNull() ?: 0L
                            val cached = ev.span.attributes["cached_tokens"]?.toIntOrNull() ?: 0
                            buildList {
                                if (tps > 0.0) add("${String.format(java.util.Locale.US, "%.1f", tps)} tok/s")
                                if (prefillMs > 0L) add("prefill ${prefillMs}ms")
                                if (cached > 0) add("cache ${cached}t")
                            }.joinToString(" · ")
                        } else _uiState.value.lastPerfSummary
                        _streamingState.update { it.copy(lastPerfSummary = perfText) }
                        _uiState.update { state ->
                            state.copy(
                                traces = (listOf(ev.span) + state.traces).take(120),
                                lastPerfSummary = perfText
                            )
                        }
                    }
                    is GraphStreamEvent.MultiAgentUpdate -> _uiState.update {
                        it.copy(multiAgentStatus = it.multiAgentStatus + (ev.role to "${ev.status}: ${ev.summary.take(60)}"))
                    }
                    is GraphStreamEvent.RunCompleted -> {
                        AgentRuntimeService.finish(getApplication())
                        val elapsed = if (runStartMs > 0L) System.currentTimeMillis() - runStartMs else _streamingState.value.thoughtDurationMs
                        if (elapsed >= 4_000L) {
                            AgentRuntimeService.notifyFinishedRun(
                                context = getApplication(),
                                title = "Run completed",
                                summary = ev.state.finalAnswer?.take(140).orEmpty().ifBlank { "Agent response ready" },
                                redactLockScreen = _uiState.value.studioPrefs.redactLockScreenNotifications
                            )
                        }
                        _streamingState.value = StreamingUiState(isRunning = false, activeNodeLabel = "READY", thoughtDurationMs = elapsed, lastPerfSummary = _streamingState.value.lastPerfSummary)
                        _uiState.update {
                            it.copy(
                                isRunning = false,
                                streamingText = "",
                                streamingThinking = "",
                                draftingToolName = null,
                                thoughtDurationMs = elapsed,
                                swarmBoard = ev.state.swarmBoard,
                                activeNodeLabel = "READY"
                            )
                        }
                        refreshAllState()
                    }
                    is GraphStreamEvent.RunFailed -> {
                        AgentRuntimeService.finish(getApplication())
                        _streamingState.value = StreamingUiState(isRunning = false, activeNodeLabel = "FAILED")
                        _uiState.update {
                            it.copy(
                                isRunning = false,
                                streamingText = "",
                                streamingThinking = "",
                                draftingToolName = null,
                                activeNodeLabel = "FAILED",
                                messages = it.messages + ChatMessage("err-${System.currentTimeMillis()}", ChatRole.ASSISTANT, "Run stopped: ${ev.error}")
                            )
                        }
                        refreshAllState()
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AgentRuntimeService.finish(getApplication())
            _streamingState.value = StreamingUiState(isRunning = false, activeNodeLabel = "ERROR")
            _uiState.update {
                it.copy(
                    isRunning = false,
                    streamingText = "",
                    streamingThinking = "",
                    draftingToolName = null,
                    activeNodeLabel = "ERROR",
                    statusBanner = t.message ?: "Execution error"
                )
            }
        }
    }

    // --- Terminal ---
    fun runTerminalCommand(cmd: String) {
        viewModelScope.launch {
            container.terminalManager.runCommand(cmd, source = "user")
            refreshAllState()
        }
    }

    fun clearTerminal() = container.terminalManager.clear()

    fun launchTermux(cmd: String) {
        val res = container.terminalManager.launchTermuxCommand(cmd)
        _uiState.update { it.copy(statusBanner = res.getOrElse { e -> e.message }) }
    }

    // --- Browser ---
    fun openBrowserUrl(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return
        val url = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed
        else if (trimmed.contains(".") && !trimmed.contains(" ")) "https://$trimmed"
        else "https://duckduckgo.com/?q=${java.net.URLEncoder.encode(trimmed, "UTF-8")}"
        viewModelScope.launch {
            container.browserController.navigate(
                url = url,
                policy = _uiState.value.policy,
                source = BrowserNavigationSource.MANUAL
            ).onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Navigation blocked: ${err.message}") }
            }
        }
    }

    fun dismissBrowserInterventionBanner() {
        container.persistentWebViewHost?.flushCookies()
        container.browserController.clearHumanInterventionNotice()
    }

    fun ingestCurrentBrowserPageToRag(collection: String = "default") {
        viewModelScope.launch {
            val res = container.browserController.readPageText(fromAgent = false)
            res.onSuccess { content ->
                val state = container.browserController.uiState.value
                val doc = withContext(Dispatchers.IO) {
                    container.ragEngine.ingestText(
                        title = state.title.ifBlank { state.currentUrl },
                        content = content,
                        sourceUri = state.currentUrl,
                        collection = collection.ifBlank { "default" }
                    )
                }
                refreshAllState()
                _uiState.update { it.copy(statusBanner = "Clipped '${doc.title}' to RAG [${doc.collection}] (${doc.chunkCount} chunks)") }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Failed to read page: ${err.message}") }
            }
        }
    }

    fun captureBrowserScreenshotToDraft() {
        viewModelScope.launch {
            val res = container.browserController.captureScreenshotToFile(container.attachmentsDir)
            res.onSuccess { file ->
                val att = MediaAttachment(
                    id = "browser-${UUID.randomUUID().toString().take(8)}",
                    path = file.absolutePath,
                    mimeType = "image/jpeg",
                    displayName = "Browser: ${container.browserController.uiState.value.title.take(20).ifBlank { "Snapshot" }}"
                )
                chatCoordinator.addDraftAttachment(att)
                _uiState.update { it.copy(statusBanner = "Attached browser screenshot to chat composer") }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Screenshot failed: ${err.message}") }
            }
        }
    }

    // --- Files & RAG ---
    fun addSafFolder(treeUri: Uri) {
        container.fileAccessManager.addSafGrant(treeUri)
        refreshAllState()
    }

    fun removeSafFolder(uriString: String) {
        container.fileAccessManager.removeSafGrant(uriString)
        refreshAllState()
    }

    fun openAllFilesSettings(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:${ctx.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
            }.onFailure {
                val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(fallback)
            }
        }
    }

    fun createWorkspaceFile(name: String, content: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.fileAccessManager.resolveLocalFile(name, _uiState.value.policy.allFilesAccessEnabled)
                    .mapCatching { f ->
                        f.parentFile?.mkdirs()
                        f.writeText(content, Charsets.UTF_8)
                        f.name
                    }
            }
            res.onSuccess { savedName ->
                refreshAllState()
                _uiState.update { it.copy(statusBanner = "Saved $savedName") }
            }.onFailure { e -> _uiState.update { it.copy(statusBanner = e.message) } }
        }
    }

    fun selectRagCollection(collection: String) {
        _uiState.update { it.copy(selectedRagCollection = collection) }
    }

    fun ingestWorkspaceFile(entry: UnifiedFileEntry, collection: String = "default") {
        viewModelScope.launch {
            val cleanCol = collection.trim().ifBlank { "default" }
            val res = withContext(Dispatchers.IO) {
                container.fileAccessManager.readTextFromSafOrLocal(entry.path, _uiState.value.policy.allFilesAccessEnabled)
                    .mapCatching { text -> container.ragEngine.ingestText(entry.name, text, entry.path, collection = cleanCol) }
            }
            res.onSuccess { doc ->
                refreshAllState()
                _uiState.update { it.copy(statusBanner = "Indexed '${doc.title}' into [${doc.collection}] (${doc.chunkCount} chunks)") }
            }.onFailure { e -> _uiState.update { it.copy(statusBanner = "Ingest error: ${e.message}") } }
        }
    }

    fun searchRag(query: String, collection: String? = null) {
        viewModelScope.launch {
            val activeCol = (collection ?: _uiState.value.selectedRagCollection).takeIf { it.isNotBlank() && !it.equals("all", ignoreCase = true) }
            val hits = withContext(Dispatchers.IO) { container.ragEngine.search(query, topK = 6, collection = activeCol) }
            _uiState.update { it.copy(ragSearchResults = hits) }
        }
    }

    fun deleteRagDoc(docId: String) {
        val title = _uiState.value.ragDocs.firstOrNull { it.docId == docId }?.title?.take(36) ?: "document"
        queueDeferredDelete(
            DeferredDeleteTask.RagDoc(
                id = "undo-${UUID.randomUUID().toString().take(8)}",
                label = "Removed \"$title\"",
                docId = docId
            )
        )
    }

    // --- Models, Free Cloud Hub & Hugging Face ---
    fun updateLlmConfig(config: LlmConfig) {
        container.persistLlmConfig(config)
        _uiState.update { it.copy(llmConfig = config) }
    }

    fun saveCloudProfile(profile: SavedCloudProfile, activate: Boolean = true) {
        container.saveCloudProfile(profile)
        if (activate) {
            val nextCfg = _uiState.value.llmConfig.copy(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = profile.baseUrl.trim(),
                apiKey = profile.apiKey.trim(),
                modelName = profile.modelName.trim(),
                contextLength = profile.contextLength.coerceAtLeast(8192),
                maxTokens = profile.maxTokens.coerceAtLeast(1024),
                activeCloudPresetId = profile.presetId,
                activeCloudProfileId = profile.effectiveId()
            )
            container.persistLlmConfig(nextCfg)
            _uiState.update {
                it.copy(
                    llmConfig = nextCfg,
                    cloudProfiles = container.listSavedCloudProfiles(),
                    statusBanner = "Activated ${profile.friendlyAccountName()} (${profile.modelName})"
                )
            }
            refreshAllState()
        } else {
            refreshAllState()
            _uiState.update {
                it.copy(statusBanner = "Saved ${profile.friendlyAccountName()} profile")
            }
        }
    }

    fun activateCloudProfile(profile: SavedCloudProfile) {
        val preset = CloudProviderCatalog.byId(profile.presetId)
        val requiresKey = preset?.requiresApiKey ?: true
        if (!profile.isReady(requiresKey)) {
            _uiState.update { it.copy(statusBanner = "Add your free API key for ${profile.displayName} in Models -> Providers first.") }
            return
        }
        saveCloudProfile(profile, activate = true)
    }

    fun fetchCloudModels(presetId: String, baseUrl: String, apiKey: String) {
        if (baseUrl.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(fetchingCloudModelsFor = presetId, cloudTestStatus = null) }
            val res = container.openAiCompatibleClient.fetchAvailableModels(baseUrl, apiKey)
            res.onSuccess { models ->
                _uiState.update {
                    it.copy(
                        fetchingCloudModelsFor = null,
                        fetchedCloudModels = it.fetchedCloudModels + (presetId to models),
                        cloudTestStatus = "Loaded ${models.size} live models from endpoint"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        fetchingCloudModelsFor = null,
                        cloudTestStatus = "Model fetch failed: ${err.message}"
                    )
                }
            }
        }
    }

    fun testCloudConnection(presetId: String, baseUrl: String, apiKey: String, modelName: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(testingCloudPresetId = presetId, cloudTestStatus = "Testing $modelName...") }
            val res = container.openAiCompatibleClient.testEndpoint(baseUrl, apiKey, modelName)
            res.onSuccess { okMsg ->
                _uiState.update {
                    it.copy(
                        testingCloudPresetId = null,
                        cloudTestStatus = "OK: $okMsg",
                        statusBanner = okMsg
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        testingCloudPresetId = null,
                        cloudTestStatus = "Error: ${err.message}"
                    )
                }
            }
        }
    }

    fun toggleAutoFailover() {
        val next = _uiState.value.llmConfig.copy(autoFailoverEnabled = !_uiState.value.llmConfig.autoFailoverEnabled)
        updateLlmConfig(next)
    }

    fun toggleOfflineLocalFallback() {
        val next = _uiState.value.llmConfig.copy(offlineLocalFallbackEnabled = !_uiState.value.llmConfig.offlineLocalFallbackEnabled)
        updateLlmConfig(next)
    }

    fun openExternalUrl(url: String) {
        val safeUrl = sanitizeExternalHttpUrl(url)
        if (safeUrl == null) {
            _uiState.update { it.copy(statusBanner = "Cannot open invalid or non-HTTP(S) URL externally.") }
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            getApplication<Application>().startActivity(intent)
        }.onFailure { err ->
            val msg = if (err is android.content.ActivityNotFoundException) {
                "No external browser app found on this device."
            } else {
                "Unable to open external browser: ${err.message ?: "unknown error"}"
            }
            _uiState.update { it.copy(statusBanner = msg) }
        }
    }

    fun searchHuggingFace(query: String) {
        if (query.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(hfSearching = true) }
            val res = container.modelHub.searchHuggingFace(query)
            res.onSuccess { list ->
                _uiState.update { it.copy(hfSearchResults = list, hfSearching = false) }
            }.onFailure { err ->
                _uiState.update { it.copy(hfSearching = false, statusBanner = "HF search failed: ${err.message}") }
            }
        }
    }

    fun setThemePreference(pref: ThemePreference) {
        container.saveThemePreference(pref)
        _uiState.update { it.copy(themePreference = pref) }
    }

    fun saveHfToken(token: String) {
        container.saveHfToken(token)
        _uiState.update { it.copy(hfTokenSet = !container.getHfToken().isNullOrBlank(), statusBanner = "Hugging Face token saved") }
    }

    fun clearHfToken() {
        container.clearHfToken()
        _uiState.update { it.copy(hfTokenSet = false, statusBanner = "Hugging Face token cleared") }
    }

    fun loadRepoFiles(repoId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(loadingRepoFilesId = repoId) }
            val res = container.modelHub.listRepoGgufFiles(repoId)
            res.onSuccess { files ->
                _uiState.update {
                    it.copy(
                        hfRepoFiles = it.hfRepoFiles + (repoId to files),
                        loadingRepoFilesId = null,
                        statusBanner = if (files.isEmpty()) "No .gguf files found in $repoId" else null
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(loadingRepoFilesId = null, statusBanner = "Failed listing files: ${err.message}") }
            }
        }
    }

    fun downloadModel(id: String, displayName: String, fileName: String, url: String) {
        lastDownloadSpec = listOf(id, displayName, fileName, url)
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            container.modelHub.downloadModel(id, displayName, fileName, url).collect { prog ->
                _uiState.update { it.copy(activeDownload = prog) }
                if (prog.isComplete) {
                    refreshAllState()
                    _uiState.update {
                        it.copy(
                            activeDownload = null,
                            statusBanner = "Downloaded $displayName! Open Installed to load."
                        )
                    }
                } else if (prog.error != null) {
                    _uiState.update { it.copy(statusBanner = "Download error: ${prog.error}") }
                }
            }
        }
    }

    fun retryLastDownload() {
        val spec = lastDownloadSpec ?: return
        downloadModel(spec[0], spec[1], spec[2], spec[3])
    }

    fun dismissDownload() {
        downloadJob?.cancel()
        _uiState.update { it.copy(activeDownload = null) }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        _uiState.update { it.copy(activeDownload = null, statusBanner = "Download paused (resumable)") }
    }

    fun importLocalGguf(uri: Uri) {
        viewModelScope.launch {
            container.modelHub.importLocalGguf(uri)
                .onSuccess { info ->
                    refreshAllState()
                    _uiState.update { it.copy(statusBanner = "Imported ${info.name} (${info.quant})") }
                }
                .onFailure { err -> _uiState.update { it.copy(statusBanner = "Import failed: ${err.message}") } }
        }
    }

    fun loadGgufModel(model: LocalModelInfo) {
        if (_uiState.value.loadingModelId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(loadingModelId = model.id) }
            try {
                val cfg = _uiState.value.llmConfig
                val preset = cfg.performancePreset
                // Never bleed 32K/64K cloud contextLength/maxTokens into on-device llama.cpp!
                val localCtx = if (cfg.providerType == ModelProviderType.LOCAL_GGUF) {
                    cfg.contextLength.coerceIn(512, preset.contextLength)
                } else {
                    preset.contextLength
                }
                val localMaxTokens = if (cfg.providerType == ModelProviderType.LOCAL_GGUF) {
                    cfg.maxTokens.coerceIn(128, preset.maxTokens)
                } else {
                    preset.maxTokens
                }
                val ramEst = container.modelHub.estimateGgufRam(model.sizeBytes, localCtx)
                val ok = withContext(Dispatchers.IO) {
                    LlamaCppBridge.loadModel(model.filePath, localCtx, cfg.threads, cfg.prefillThreads)
                }
                if (ok) {
                    container.modelRegistryStore.setActiveModel(model.id)
                    updateLlmConfig(
                        cfg.copy(
                            providerType = ModelProviderType.LOCAL_GGUF,
                            modelName = model.name,
                            contextLength = localCtx,
                            maxTokens = localMaxTokens
                        )
                    )
                    val ramNote = ramEst.warning?.let { " · RAM note: $it" } ?: ""
                    _uiState.update {
                        it.copy(
                            lowMemoryNotice = null,
                            localBenchmarkResult = null,
                            statusBanner = "Loaded ${model.name} (ctx $localCtx)$ramNote"
                        )
                    }
                } else {
                    val hint = when {
                        !LlamaCppBridge.isBackendCompiled() -> " (Native llama.cpp backend not compiled yet)"
                        ramEst.warning != null -> " (${ramEst.warning})"
                        else -> ""
                    }
                    _uiState.update { it.copy(statusBanner = "Could not load ${model.name}$hint") }
                }
            } finally {
                _uiState.update { it.copy(loadingModelId = null) }
                refreshAllState()
            }
        }
    }

    fun applyPerformancePreset(preset: PerformancePreset) {
        val topo = container.cpuTopology
        val nextCfg = _uiState.value.llmConfig.copy(
            performancePreset = preset,
            contextLength = preset.contextLength,
            maxTokens = preset.maxTokens,
            threads = topo.recommendedDecodeThreads,
            prefillThreads = topo.recommendedPrefillThreads
        )
        updateLlmConfig(nextCfg)
        val loadedPath = _uiState.value.loadedGgufPath
        if (loadedPath.isNotBlank()) {
            val loadedModel = _uiState.value.installedModels.firstOrNull { it.filePath == loadedPath }
            if (loadedModel != null) {
                loadGgufModel(loadedModel)
                _uiState.update {
                    it.copy(statusBanner = "Applied ${preset.label} preset (ctx ${preset.contextLength}, ${nextCfg.threads}/${nextCfg.prefillThreads} threads) — reloading ${loadedModel.name}")
                }
                return
            }
        }
        _uiState.update {
            it.copy(statusBanner = "Applied ${preset.label} preset (ctx ${preset.contextLength}, ${nextCfg.threads}/${nextCfg.prefillThreads} threads)")
        }
    }

    fun unloadGgufModel() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { LlamaCppBridge.unloadModel() }
            refreshAllState()
        }
    }

    fun deleteLocalModel(model: LocalModelInfo) {
        viewModelScope.launch {
            val prevState = _uiState.value
            val wasLoaded = prevState.loadedGgufPath == model.filePath ||
                LlamaCppBridge.loadedPath() == model.filePath
            val nextCfg = ModelHubRepository.resolveConfigAfterModelDeletion(
                currentConfig = prevState.llmConfig,
                deletedModel = model,
                loadedGgufPath = if (wasLoaded) model.filePath else prevState.loadedGgufPath,
                availableCloudProfiles = prevState.cloudProfiles
            )
            withContext(Dispatchers.IO) {
                modelsCoordinator.deleteInstalledModel(model, forceUnload = wasLoaded)
            }
            if (nextCfg != null) {
                updateLlmConfig(nextCfg)
            }
            if (wasLoaded) {
                _uiState.update {
                    it.copy(
                        loadedGgufPath = "",
                        loadedLoraPath = "",
                        localBenchmarkResult = null
                    )
                }
            }
            refreshAllState()
            val suffix = when {
                nextCfg == null -> ""
                nextCfg.providerType == ModelProviderType.OPENAI_COMPATIBLE -> " · switched to ${nextCfg.modelName}"
                else -> " · reset active engine"
            }
            _uiState.update { it.copy(statusBanner = "Deleted model '${model.name}'$suffix") }
        }
    }

    // --- MCP, Notes, Tasks, Traces & Evals ---
    fun addNote(title: String, content: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.notesTasksStore.upsertNote(NoteRecord("note-${UUID.randomUUID().toString().take(8)}", title, content))
            }
            refreshAllState()
        }
    }

    fun deleteNote(id: String) {
        val title = _uiState.value.notes.firstOrNull { it.id == id }?.title?.take(36) ?: "note"
        queueDeferredDelete(
            DeferredDeleteTask.Note(
                id = "undo-${UUID.randomUUID().toString().take(8)}",
                label = "Deleted note \"$title\"",
                noteId = id
            )
        )
    }

    fun addTask(title: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.notesTasksStore.upsertTask(TaskRecord("task-${UUID.randomUUID().toString().take(8)}", title))
            }
            refreshAllState()
        }
    }

    fun completeTask(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { container.notesTasksStore.completeTask(id) }
            refreshAllState()
        }
    }

    fun toggleTaskDone(task: TaskRecord) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { workspaceLabCoordinator.toggleTaskDone(task) }
            refreshAllState()
        }
    }

    fun deleteTask(id: String) {
        val title = _uiState.value.tasks.firstOrNull { it.id == id }?.title?.take(36) ?: "task"
        queueDeferredDelete(
            DeferredDeleteTask.Task(
                id = "undo-${UUID.randomUUID().toString().take(8)}",
                label = "Deleted task \"$title\"",
                taskId = id
            )
        )
    }

    fun addMcpServer(name: String, url: String, authHeader: String = "") {
        container.mcpServerConfigStore.upsertServer(
            McpServerConfig("srv-${UUID.randomUUID().toString().take(6)}", name.trim(), "HTTP", url.trim(), true, authHeader.trim())
        )
        syncMcpServers()
    }

    fun syncMcpServers() {
        viewModelScope.launch {
            val tools = container.mcpClientManager.refreshAndRegisterAll()
            val health = container.mcpClientManager.serverHealth()
            val failedCount = health.values.count { !it.ok }
            val msg = if (failedCount > 0) {
                "Synced ${tools.size} MCP tools ($failedCount server error${if (failedCount == 1) "" else "s"})"
            } else {
                "Synced ${tools.size} MCP tools"
            }
            _uiState.update {
                it.copy(
                    discoveredMcpTools = tools,
                    mcpToolInfos = container.mcpClientManager.discoveredToolInfos(),
                    mcpResources = container.mcpClientManager.discoveredResources(),
                    mcpServerHealth = health,
                    statusBanner = msg
                )
            }
            refreshAllState()
        }
    }

    fun removeMcpServer(id: String) {
        container.mcpServerConfigStore.deleteServer(id)
        syncMcpServers()
    }

    fun saveWorkspaceSnippet(relativePath: String, content: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.fileAccessManager.resolveLocalFile(relativePath, _uiState.value.policy.allFilesAccessEnabled)
            res.onSuccess { file ->
                runCatching {
                    file.parentFile?.mkdirs()
                    file.writeText(content, Charsets.UTF_8)
                    val rel = container.fileAccessManager.relativizeIfWorkspace(file)
                    _uiState.update { it.copy(statusBanner = "Saved snippet to $rel") }
                    refreshAllState()
                }.onFailure { err ->
                    _uiState.update { it.copy(statusBanner = "Save failed: ${err.message}") }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Save blocked: ${err.message}") }
            }
        }
    }

    fun runEvalSuite() {
        if (_uiState.value.evalRunning) return
        viewModelScope.launch {
            _uiState.update { it.copy(evalRunning = true) }
            val report = container.evalSuite.runFullSuite()
            _uiState.update {
                it.copy(
                    evalRunning = false,
                    evalReport = report,
                    statusBanner = "Evals complete: ${(report.goldenPassRate * 100).toInt()}% golden, ${report.reliabilityPassedRuns}/${report.reliabilityTotalRuns} reliability"
                )
            }
        }
    }

    fun runHarnessBenchmark(useActiveModel: Boolean = false) {
        if (_uiState.value.benchmarkRunning) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    benchmarkRunning = true,
                    statusBanner = if (useActiveModel) "Running fixed-model Harness Benchmark on active model..." else "Running fixed-model Harness Benchmark (offline Mock)..."
                )
            }
            val cfg = if (useActiveModel) container.currentLlmConfig else LlmConfig(ModelProviderType.MOCK)
            val client = if (useActiveModel) container.clientForConfig(cfg, allowFailover = false) else container.mockLlmClient
            val policy = _uiState.value.policy.copy(mode = PermissionMode.UNRESTRICTED)
            val report = withContext(Dispatchers.IO) {
                container.evalSuite.runHarnessBenchmark(
                    llmClient = client,
                    config = cfg,
                    policy = policy
                )
            }
            _uiState.update {
                it.copy(
                    benchmarkRunning = false,
                    benchmarkReport = report,
                    statusBanner = "Benchmark (${report.harnessProfileLabel}): ${(report.passRate * 100).toInt()}% (${report.passedCount}/${report.totalCount}) · ${report.totalTokens} tok"
                )
            }
        }
    }

    fun exportTraces() {
        viewModelScope.launch {
            val file: File = withContext(Dispatchers.IO) { container.tracingRecorder.exportJsonl(container.tracesDir) }
            _uiState.update { it.copy(statusBanner = "Exported traces to ${file.name}") }
        }
    }

    // --- GitHub & Self-Updater ---
    fun saveGitHubConfig(repo: String, pat: String?) {
        container.saveGitHubConfig(repo, pat)
        _uiState.update {
            it.copy(
                githubDefaultRepo = container.getGitHubDefaultRepo(),
                githubPatSet = !container.getGitHubPat().isNullOrBlank(),
                statusBanner = "GitHub config saved (${container.getGitHubDefaultRepo()})"
            )
        }
    }

    fun clearGitHubPat() {
        container.clearGitHubPat()
        _uiState.update { it.copy(githubPatSet = false, statusBanner = "GitHub PAT cleared") }
    }

    fun checkForUpdates() {
        if (_uiState.value.checkingUpdate) return
        viewModelScope.launch {
            _uiState.update { it.copy(checkingUpdate = true) }
            val res = container.appUpdater.checkForUpdate(
                repoSlug = container.getGitHubDefaultRepo(),
                currentVersion = com.localagent.app.BuildConfig.VERSION_NAME
            )
            res.onSuccess { check ->
                _uiState.update {
                    it.copy(
                        checkingUpdate = false,
                        latestRelease = check.release,
                        updateAvailable = check.isUpdateAvailable,
                        statusBanner = if (check.isUpdateAvailable) {
                            "Update available: ${check.release.tagName}!"
                        } else {
                            "Up to date (v${com.localagent.app.BuildConfig.VERSION_NAME})"
                        }
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        checkingUpdate = false,
                        statusBanner = "Update check failed: ${err.message}"
                    )
                }
            }
        }
    }

    fun downloadAndInstallUpdate(ctx: Context) {
        val rel = _uiState.value.latestRelease ?: return
        viewModelScope.launch {
            runCatching {
                container.appUpdater.downloadApk(ctx, rel).collect { prog ->
                    _uiState.update { it.copy(updateDownloadProgress = prog) }
                    if (prog.isComplete) {
                        _uiState.update { it.copy(statusBanner = "Launching installer for ${rel.tagName}...") }
                    } else if (prog.error != null) {
                        _uiState.update { it.copy(statusBanner = "Update download failed: ${prog.error}") }
                    }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Update error: ${err.message}") }
            }
        }
    }

    fun clearBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    // --- Wave 1 Add-On Pack 1: Security & Storage Health ---
    fun refreshSecurityStorageHealth() {
        viewModelScope.launch(Dispatchers.IO) {
            val health = runCatching { container.checkpointStore.getStorageHealthStats() }.getOrNull()
            val snapBytes = container.computeSnapshotsDiskBytes()
            val hwBacked = runCatching { container.isHardwareKeystoreActive() }.getOrDefault(false)
            val auditEvents = GuardrailsEngine.recentSecurityEvents(limit = 50)
            _uiState.update {
                it.copy(
                    storageHealth = health,
                    snapshotDiskBytes = snapBytes,
                    keystoreHardwareBacked = hwBacked,
                    securityAuditEvents = auditEvents
                )
            }
        }
    }

    fun pruneAndVacuumDatabase() {
        viewModelScope.launch(Dispatchers.IO) {
            val beforeKb = (_uiState.value.storageHealth?.dbSizeBytes ?: 0L) / 1024L
            val after = runCatching { container.checkpointStore.pruneAndVacuum() }.getOrNull()
            val afterKb = (after?.dbSizeBytes ?: 0L) / 1024L
            val snapBytes = container.computeSnapshotsDiskBytes()
            withContext(Dispatchers.Main) {
                _uiState.update {
                    it.copy(
                        storageHealth = after ?: it.storageHealth,
                        snapshotDiskBytes = snapBytes,
                        statusBanner = if (after != null) {
                            "Pruned & vacuumed DB (${beforeKb} KB → ${afterKb} KB · ${after.checkpointCount} checkpoints)"
                        } else {
                            "Database prune completed"
                        }
                    )
                }
                refreshAllState()
            }
        }
    }

    fun resetAllSecretsConfirmed() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { container.resetAllSecrets() }
            withContext(Dispatchers.Main) {
                refreshAllState()
                _uiState.update {
                    it.copy(
                        statusBanner = "All saved API keys, tokens, and MCP auth headers were wiped."
                    )
                }
            }
        }
    }

    // --- Wave 1 Add-On Pack 2: Smart GGUF RAM Estimator & Quick Benchmark ---
    fun estimateGgufRam(
        fileBytes: Long,
        nCtx: Int = _uiState.value.llmConfig.performancePreset.contextLength
    ): GgufRamEstimate = container.modelHub.estimateGgufRam(fileBytes, nCtx)

    fun benchmarkActiveLocalModel() {
        if (_uiState.value.isBenchmarkingLocal) return
        if (_uiState.value.isRunning) {
            _uiState.update { it.copy(statusBanner = "Wait for the active chat turn to finish before benchmarking.") }
            return
        }
        if (!LlamaCppBridge.isModelLoaded()) {
            _uiState.update { it.copy(statusBanner = "Load a local .gguf model first to benchmark it.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBenchmarkingLocal = true) }
            val result = withContext(Dispatchers.IO) {
                container.modelHub.benchmarkActiveModel(maxGenTokens = 24)
            }
            _uiState.update {
                it.copy(
                    isBenchmarkingLocal = false,
                    localBenchmarkResult = result,
                    statusBanner = if (result.success) {
                        "Benchmark: prefill ${"%.1f".format(result.prefillTps)} tok/s · decode ${"%.1f".format(result.decodeTps)} tok/s (${result.kvMode})"
                    } else {
                        "Benchmark failed: ${result.error ?: "Unknown error"}"
                    }
                )
            }
        }
    }

    fun onLowMemoryTrim(level: Int) {
        if (!LlamaCppBridge.isModelLoaded()) return
        if (_uiState.value.isRunning && _uiState.value.llmConfig.providerType == ModelProviderType.LOCAL_GGUF) {
            stopRun()
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                LlamaCppBridge.unloadModel()
            }
            _uiState.update {
                it.copy(
                    loadedGgufPath = "",
                    loadedLoraPath = "",
                    localBenchmarkResult = null,
                    lowMemoryNotice = "Local GGUF was safely unloaded because Android signaled critical memory pressure (level $level). Reload it anytime when free RAM recovers."
                )
            }
            refreshAllState()
        }
    }

    fun dismissLowMemoryNotice() {
        _uiState.update { it.copy(lowMemoryNotice = null) }
    }

    // --- Wave 1 Add-On Pack 3: Granular File Rollback Inspector ---
    fun refreshThreadSnapshots(threadId: String = _uiState.value.threadId) {
        viewModelScope.launch(Dispatchers.IO) {
            val snaps = container.graphEngine.listThreadSnapshots(threadId)
            _uiState.update { it.copy(threadSnapshots = snaps) }
        }
    }

    fun getSnapshotDiffPreview(snapshotId: String): String =
        container.graphEngine.getSnapshotDiffPreview(_uiState.value.threadId, snapshotId)

    fun restoreSingleSnapshot(snapshotId: String) {
        val tid = _uiState.value.threadId
        viewModelScope.launch(Dispatchers.IO) {
            val res = container.graphEngine.restoreSingleSnapshot(tid, snapshotId)
            withContext(Dispatchers.Main) {
                res.onSuccess { msg ->
                    _uiState.update { it.copy(statusBanner = msg) }
                    refreshAllState()
                }.onFailure { err ->
                    _uiState.update { it.copy(statusBanner = "Restore failed: ${err.message}") }
                }
            }
        }
    }

    // --- Wave 3 (v1.4.8): Vision/Camera, Full-Text Chat Search, Backup/Restore, MCP Explorer & Automations ---
    fun attachImageUri(uri: Uri) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                ImageAttachmentHelper.compressAndSaveFromUri(
                    context = getApplication(),
                    uri = uri,
                    attachmentsDir = container.attachmentsDir
                )
            }
            res.onSuccess { att ->
                chatCoordinator.addDraftAttachment(att)
                _uiState.update { it.copy(statusBanner = "Attached image '${att.displayName}' (${att.width}×${att.height})") }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Image attach failed: ${err.message}") }
            }
        }
    }

    fun createCameraCaptureUri(): Uri? {
        return runCatching {
            val ctx = getApplication<Application>()
            container.attachmentsDir.mkdirs()
            val outFile = File(container.attachmentsDir, "camera_raw_${System.currentTimeMillis()}.jpg")
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile)
        }.getOrNull()
    }

    fun onCameraPhotoCaptured(uri: Uri) {
        attachImageUri(uri)
    }

    fun removeDraftAttachment(id: String) {
        chatCoordinator.removeDraftAttachment(id)
    }

    fun searchThreadsFullText(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _uiState.update { it.copy(matchingThreadIds = null) }
            return
        }
        viewModelScope.launch {
            val hits = withContext(Dispatchers.IO) {
                runCatching { container.checkpointStore.searchThreadIdsByContent(trimmed, limit = 50).toSet() }
                    .getOrDefault(emptySet())
            }
            _uiState.update { it.copy(matchingThreadIds = hits) }
        }
    }

    fun exportBackupArchive() {
        viewModelScope.launch {
            val backupsDir = File(container.workspaceDir, ".harness/backups").apply { mkdirs() }
            val destZip = File(backupsDir, "ai-assistant-backup-${System.currentTimeMillis()}.zip")
            val nonSecretJson = """{"theme":"${container.getThemePreference().name}","persona":"${container.getActivePersonaId()}","githubRepo":"${container.getGitHubDefaultRepo()}","secretsExcluded":true}"""
            val res = withContext(Dispatchers.IO) {
                BackupManager.exportBackupZip(
                    workspaceDir = container.workspaceDir,
                    destZipFile = destZip,
                    sqliteDbFile = container.dbFile,
                    nonSecretSettingsJson = nonSecretJson
                )
            }
            res.onSuccess { summary ->
                _uiState.update {
                    it.copy(statusBanner = "Exported backup (${summary.includedEntries} items, ${summary.totalBytes / 1024L} KB, secrets excluded) -> .harness/backups/${destZip.name}")
                }
                // Offer Android Share sheet so the user can save to Drive/Downloads
                runCatching {
                    val ctx = getApplication<Application>()
                    val shareUri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", destZip)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, shareUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(Intent.createChooser(intent, "Save AI Assistant Local Backup").apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
                refreshAllState()
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Backup export failed: ${err.message}") }
            }
        }
    }

    fun restoreBackupArchive(uri: Uri) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val res = withContext(Dispatchers.IO) {
                val tempZip = File(ctx.cacheDir, "restore_${System.currentTimeMillis()}.zip")
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        tempZip.outputStream().use { out -> input.copyTo(out) }
                    } ?: error("Cannot open selected backup archive")
                    BackupManager.restoreBackupZip(
                        sourceZipFile = tempZip,
                        workspaceDir = container.workspaceDir
                    )
                } finally {
                    tempZip.delete()
                }
            }
            res.onSuccess { summary ->
                refreshAllState()
                _uiState.update {
                    it.copy(statusBanner = "Restored ${summary.restoredEntries} workspace items (skipped ${summary.skippedUnsafeEntries} unsafe/non-workspace entries)")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Restore failed: ${err.message}") }
            }
        }
    }

    fun testMcpTool(registeredToolName: String, argsJson: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.mcpClientManager.testInvokeTool(registeredToolName, argsJson)
            }
            val text = res.fold(
                onSuccess = { "OK ($registeredToolName):\n${it.take(1200)}" },
                onFailure = { "ERR ($registeredToolName): ${it.message}" }
            )
            _uiState.update { it.copy(mcpExplorerOutput = text) }
        }
    }

    fun readMcpResource(serverId: String, uri: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.mcpClientManager.readResource(serverId, uri)
            }
            val text = res.fold(
                onSuccess = { "Resource [$uri]:\n${it.take(1200)}" },
                onFailure = { "ERR [$uri]: ${it.message}" }
            )
            _uiState.update { it.copy(mcpExplorerOutput = text) }
        }
    }

    fun clearMcpExplorerOutput() {
        _uiState.update { it.copy(mcpExplorerOutput = null) }
    }

    fun toggleAutomation(id: String, enabled: Boolean) {
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                AutomationScheduler.toggleRoutine(getApplication(), id, enabled)
            }
            _uiState.update {
                it.copy(
                    automations = updated,
                    statusBanner = if (enabled) "Scheduled automation enabled (read-only sandbox)" else "Scheduled automation paused"
                )
            }
        }
    }

    // --- v1.4.11: Studio UX Prefs, 7-Language UI, Power Controls, Bridges, Marketplace & Launcher Icons ---

    fun updateStudioPrefs(transform: (StudioUxPreferences) -> StudioUxPreferences) {
        val previous = _uiState.value.studioPrefs
        val updated = transform(previous)
        _uiState.update { it.copy(studioPrefs = updated) }
        AgentRuntimeService.updatePowerPrefs(updated.power)
        if (updated.browserDesktopMode != previous.browserDesktopMode) {
            container.persistentWebViewHost?.setDesktopMode(
                enabled = updated.browserDesktopMode,
                reloadIfChanged = true
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            container.saveStudioUxPreferences(updated)
        }
    }

    fun setAppLanguage(language: AppLanguage) {
        updateStudioPrefs { it.copy(appLanguageTag = language.tag) }
        _uiState.update { it.copy(statusBanner = "Language set to ${language.nativeLabel}") }
    }

    fun setLauncherIcon(variant: LauncherIconVariant) {
        val applied = LauncherIconSwitcher.applyVariant(getApplication(), variant)
        updateStudioPrefs { it.copy(launcherIcon = variant) }
        _uiState.update {
            it.copy(
                statusBanner = if (applied) {
                    "Launcher icon updated to ${variant.label}"
                } else {
                    "Saved icon preference (${variant.label})"
                }
            )
        }
    }

    fun refreshSystemBridges() {
        viewModelScope.launch {
            val (shizuku, otg) = withContext(Dispatchers.IO) {
                val sh = container.shizukuBridge.inspectStatus()
                container.usbOtgBridge.listAttachedDevices()
                sh to container.usbOtgBridge.status.value
            }
            _uiState.update { it.copy(shizukuStatus = shizuku, usbOtgStatus = otg) }
        }
    }

    fun runShizukuCommand(command: String) {
        val clean = command.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val res = container.shizukuBridge.runCommand(clean)
            res.onSuccess { out ->
                val msg = buildString {
                    appendLine("$ [shizuku] $clean (exit=${out.exitCode})")
                    if (out.stdout.isNotBlank()) appendLine(out.stdout.trimEnd())
                    if (out.stderr.isNotBlank()) appendLine(out.stderr.trimEnd())
                }.trim()
                container.terminalManager.appendExternalOutput(msg, isError = out.exitCode != 0)
            }.onFailure { err ->
                container.terminalManager.appendExternalOutput(
                    "Shizuku error: ${err.message}",
                    isError = true
                )
            }
            refreshSystemBridges()
        }
    }

    fun toggleUsbOtgBridge(enable: Boolean) {
        viewModelScope.launch {
            val st = withContext(Dispatchers.IO) {
                if (enable) {
                    container.usbOtgBridge.start().getOrElse { container.usbOtgBridge.status.value }
                } else {
                    container.usbOtgBridge.stop()
                    container.usbOtgBridge.status.value
                }
            }
            _uiState.update {
                it.copy(
                    usbOtgStatus = st,
                    statusBanner = if (st.running) {
                        "USB-C OTG Bridge listening on http://${st.host}:${st.port}"
                    } else {
                        "USB-C OTG Bridge stopped"
                    }
                )
            }
        }
    }

    fun requestUsbDevicePermission(deviceName: String) {
        val ok = container.usbOtgBridge.requestPermissionForDevice(deviceName)
        _uiState.update {
            it.copy(
                statusBanner = if (ok) "Requested USB permission for $deviceName" else "USB device not found"
            )
        }
    }

    fun refreshMarketplaceCatalog() {
        viewModelScope.launch {
            val (items, installed) = withContext(Dispatchers.IO) {
                val all = container.marketplaceRepository.catalogItems()
                val inst = all.filter { container.marketplaceRepository.isInstalled(it) }.map { it.id }.toSet()
                all to inst
            }
            _uiState.update {
                it.copy(marketplaceItems = items, installedMarketplaceIds = installed)
            }
        }
    }

    private fun tryAcquireMarketplaceBusy(itemId: String): Boolean {
        var acquired = false
        _uiState.update { state ->
            val (ok, next) = tryAcquireBusyMarketplaceId(state.busyMarketplaceIds, itemId)
            acquired = ok
            if (ok) state.copy(busyMarketplaceIds = next) else state
        }
        return acquired
    }

    private fun releaseMarketplaceBusy(itemId: String) {
        _uiState.update { state ->
            state.copy(busyMarketplaceIds = state.busyMarketplaceIds - itemId)
        }
    }

    fun installMarketplaceItem(item: MarketplaceItem) {
        if (!tryAcquireMarketplaceBusy(item.id)) return
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    container.marketplaceRepository.installItem(item)
                }
                refreshMarketplaceCatalog()
                refreshAllState()
                if (item.kind == com.localagent.app.core.marketplace.MarketplaceItemKind.MCP_SERVER) {
                    syncMcpServers()
                }
                _uiState.update {
                    it.copy(statusBanner = res.getOrElse { err -> "Install failed: ${err.message}" })
                }
            } finally {
                releaseMarketplaceBusy(item.id)
            }
        }
    }

    fun uninstallMarketplaceItem(item: MarketplaceItem) {
        if (!tryAcquireMarketplaceBusy(item.id)) return
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    container.marketplaceRepository.uninstallItem(item)
                }
                refreshMarketplaceCatalog()
                refreshAllState()
                if (item.kind == com.localagent.app.core.marketplace.MarketplaceItemKind.MCP_SERVER) {
                    syncMcpServers()
                }
                _uiState.update {
                    it.copy(statusBanner = res.getOrElse { err -> "Remove failed: ${err.message}" })
                }
            } finally {
                releaseMarketplaceBusy(item.id)
            }
        }
    }

    fun importCustomMarketplaceUrl(url: String, onComplete: (Result<Int>) -> Unit = {}) {
        val trimmed = url.trim()
        var acquired = false
        _uiState.update { state ->
            if (state.isImportingCatalog) {
                acquired = false
                state
            } else {
                acquired = true
                state.copy(isImportingCatalog = true)
            }
        }
        if (!acquired) return
        viewModelScope.launch {
            val res = try {
                val r = container.marketplaceRepository.importCustomMarketplaceUrl(trimmed)
                if (r.isSuccess) {
                    refreshMarketplaceCatalog()
                }
                _uiState.update {
                    it.copy(
                        isImportingCatalog = false,
                        statusBanner = r.fold(
                            onSuccess = { count -> "Imported $count items from custom marketplace" },
                            onFailure = { err -> "Marketplace import failed: ${err.message}" }
                        )
                    )
                }
                r
            } catch (e: kotlinx.coroutines.CancellationException) {
                _uiState.update { it.copy(isImportingCatalog = false) }
                throw e
            } catch (t: Throwable) {
                val fail = Result.failure<Int>(t)
                _uiState.update {
                    it.copy(
                        isImportingCatalog = false,
                        statusBanner = "Marketplace import failed: ${t.message ?: "Unknown error"}"
                    )
                }
                fail
            }
            onComplete(res)
        }
    }

    // ==================== v1.4.13 Antigravity Dec 2026 Full Parity Actions ====================

    fun askSideQuestion(question: String) {
        val clean = question.trim()
        if (clean.isEmpty()) return
        val sideId = "btw-${UUID.randomUUID().toString().take(8)}"
        _uiState.update {
            it.copy(
                activeSideQuestion = SideQuestionTurn(
                    id = sideId,
                    question = clean,
                    isLoading = true,
                    modelLabel = it.llmConfig.modelName
                )
            )
        }
        viewModelScope.launch {
            val s = _uiState.value
            val contextExcerpt = s.messages.takeLast(6).joinToString("\n") { m ->
                "[${m.role.name}] ${m.content.take(360)}"
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val cfg = container.hydrateLlmConfigSecrets(container.currentLlmConfig)
                    val client = container.clientForConfig(cfg, allowFailover = true)
                    val resp = client.generate(
                        LlmRequest(
                            messages = listOf(
                                ChatMessage(
                                    "btw-sys",
                                    ChatRole.SYSTEM,
                                    "You are answering an ephemeral `/btw` side question. Be concise, direct, and factual. Do not call tools or alter files."
                                ),
                                ChatMessage(
                                    "btw-usr",
                                    ChatRole.USER,
                                    buildString {
                                        if (contextExcerpt.isNotBlank()) {
                                            appendLine("Recent thread context (read-only):")
                                            appendLine(contextExcerpt)
                                            appendLine()
                                        }
                                        append("Side question: $clean")
                                    }
                                )
                            ),
                            tools = emptyList(),
                            config = cfg.copy(maxTokens = minOf(cfg.maxTokens, 1024))
                        )
                    )
                    resp.content.trim().ifBlank { "(No answer returned)" }
                }
            }
            _uiState.update { cur ->
                val active = cur.activeSideQuestion
                if (active?.id != sideId) cur
                else cur.copy(
                    activeSideQuestion = result.fold(
                        onSuccess = { ans -> active.copy(answer = ans, isLoading = false, error = null) },
                        onFailure = { err -> active.copy(isLoading = false, error = err.message ?: "Side question failed") }
                    )
                )
            }
        }
    }

    fun dismissSideQuestion() {
        _uiState.update { it.copy(activeSideQuestion = null) }
    }

    fun promoteSideQuestionToChat() {
        val side = _uiState.value.activeSideQuestion ?: return
        if (side.answer.isBlank()) return
        val tid = _uiState.value.threadId
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val curState = container.graphEngine.getLatestState(tid) ?: AgentGraphState(
                    threadId = tid,
                    traceId = "tr-btw-${UUID.randomUUID().toString().take(8)}",
                    userPrompt = side.question,
                    policy = _uiState.value.policy
                )
                val uMsg = ChatMessage(id = "msg-btw-u-${side.id}", role = ChatRole.USER, content = "/btw ${side.question}")
                val aMsg = ChatMessage(
                    id = "msg-btw-a-${side.id}",
                    role = ChatRole.ASSISTANT,
                    content = side.answer,
                    modelLabel = side.modelLabel
                )
                container.graphEngine.saveExternalState(
                    curState.copy(
                        messages = curState.messages + uMsg + aMsg,
                        finalAnswer = side.answer,
                        status = GraphRunStatus.COMPLETED,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
            val updated = withContext(Dispatchers.IO) {
                container.graphEngine.getLatestState(tid)?.messages?.filter { it.role != ChatRole.SYSTEM }.orEmpty()
            }
            _uiState.update {
                it.copy(
                    messages = updated,
                    activeSideQuestion = null,
                    statusBanner = "Promoted /btw side answer into conversation"
                )
            }
            refreshAllState()
        }
    }

    fun forkConversation(upToMessageId: String? = null, followUpPrompt: String = "") {
        val srcId = _uiState.value.threadId
        val srcProjectId = _uiState.value.activeProjectId
        val srcTitle = _uiState.value.threadMetadata[srcId]?.customTitle?.takeIf { it.isNotBlank() }
            ?: _uiState.value.messages.firstOrNull { it.role == ChatRole.USER }?.content?.take(36)
            ?: "Conversation"
        viewModelScope.launch {
            val forked = withContext(Dispatchers.IO) {
                container.graphEngine.forkThread(sourceThreadId = srcId, upToMessageId = upToMessageId)
            }
            if (forked == null) {
                _uiState.update { it.copy(statusBanner = "Nothing to fork yet in this conversation") }
                return@launch
            }
            withContext(Dispatchers.IO) {
                container.renameThread(forked.threadId, "Fork · $srcTitle")
                container.setThreadProject(forked.threadId, srcProjectId, System.currentTimeMillis())
            }
            _streamingState.value = StreamingUiState()
            _uiState.update {
                it.copy(
                    threadId = forked.threadId,
                    messages = forked.messages.filter { m -> m.role != ChatRole.SYSTEM },
                    currentPlan = forked.plan,
                    pendingApproval = null,
                    pendingQuestion = null,
                    activeSideQuestion = null,
                    swarmBoard = forked.swarmBoard,
                    isRunning = false,
                    activeNodeLabel = "FORKED",
                    statusBanner = "Forked conversation (pre-fork file edits protected)"
                )
            }
            refreshAllState()
            if (followUpPrompt.isNotBlank()) {
                sendMessage(followUpPrompt)
            }
        }
    }

    fun selectThemePreset(presetId: String) {
        val preset = container.customThemeManager.findById(presetId)
        updateStudioPrefs { it.copy(activeThemePresetId = preset.id) }
        _uiState.update {
            it.copy(
                availableThemes = container.customThemeManager.listThemes(),
                activeThemePreset = preset,
                statusBanner = "Theme preset: ${preset.name}"
            )
        }
    }

    fun deleteCustomTheme(presetId: String) {
        val deleted = container.customThemeManager.deleteCustomTheme(presetId)
        if (deleted) {
            val fallbackId = if (_uiState.value.activeThemePreset.id == presetId) "studio_default" else _uiState.value.activeThemePreset.id
            selectThemePreset(fallbackId)
        }
    }

    fun inspectActiveProjectHooks(): com.localagent.app.core.guardrails.HookInspectionSummary {
        val s = _uiState.value
        val proj = s.projects.firstOrNull { it.id == s.activeProjectId }
        val dir = proj?.takeIf { !it.isSaf }?.let { File(it.rootPath) } ?: container.workspaceDir
        return container.workspaceTrustManager.inspectProjectHooks(dir)
    }

    fun trustActiveProject() {
        val projId = _uiState.value.activeProjectId ?: return
        container.workspaceTrustManager.trustProject(projId)
        _uiState.update {
            it.copy(
                activeProjectTrusted = true,
                statusBanner = "Workspace trusted — project hooks, custom agents & MCP enabled"
            )
        }
    }

    fun restrictActiveProject() {
        val projId = _uiState.value.activeProjectId ?: return
        container.workspaceTrustManager.revokeProjectTrust(projId)
        _uiState.update {
            it.copy(
                activeProjectTrusted = false,
                statusBanner = "Workspace moved to Restricted Mode"
            )
        }
    }

    fun approvePluginAfterReview(pluginId: String) {
        container.workspaceTrustManager.approvePluginAfterReview(pluginId)
        _uiState.update {
            it.copy(
                pausedPluginIds = container.workspaceTrustManager.pausedPlugins(),
                statusBanner = "Plugin '$pluginId' reviewed and approved"
            )
        }
    }

    fun importWorkstationPairing(rawLinkOrJson: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.workstationBridgeManager.parseAndImportPairing(rawLinkOrJson)
            }
            res.fold(
                onSuccess = { imported ->
                    val probed = container.workstationBridgeManager.probeWorkstation(imported.workstation.id)
                        ?: imported.workstation
                    _uiState.update {
                        it.copy(
                            pairedWorkstations = container.workstationBridgeManager.listWorkstations(),
                            statusBanner = "Paired workstation '${probed.name}' (${probed.status})"
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusBanner = "Pairing failed: ${err.message}") }
                }
            )
        }
    }

    fun probeWorkstations() {
        viewModelScope.launch {
            val stations = withContext(Dispatchers.IO) {
                container.workstationBridgeManager.listWorkstations().map { st ->
                    container.workstationBridgeManager.probeWorkstation(st.id) ?: st
                }
            }
            _uiState.update { it.copy(pairedWorkstations = stations) }
        }
    }

    fun selectWorkstation(workstationId: String, unlockedNow: Boolean = false) {
        if (workstationId.isBlank()) {
            updateStudioPrefs { it.copy(activeWorkstationId = "") }
            _uiState.update {
                it.copy(
                    activeWorkstationId = "",
                    statusBanner = "Switched to On-Device Local execution"
                )
            }
            return
        }
        val station = container.workstationBridgeManager.listWorkstations().firstOrNull { it.id == workstationId }
            ?: return
        if (unlockedNow) {
            container.workstationBridgeManager.markUnlocked(station.id)
        }
        if (!container.workstationBridgeManager.isUnlocked(station)) {
            _uiState.update { it.copy(statusBanner = "Authenticate with biometrics/screen lock to unlock '${station.name}'") }
            return
        }
        val remoteCfg = container.workstationBridgeManager.buildLlmConfigForWorkstation(station, container.currentLlmConfig)
        container.persistLlmConfig(remoteCfg)
        updateStudioPrefs { it.copy(activeWorkstationId = station.id) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.workstationBridgeManager.buildMcpConfigForWorkstation(station)?.let { mcpCfg ->
                    container.mcpServerConfigStore.upsertServer(mcpCfg)
                }
                container.workstationBridgeManager.probeWorkstation(station.id)
            }
            syncMcpServers()
            _uiState.update {
                it.copy(
                    llmConfig = remoteCfg,
                    activeWorkstationId = station.id,
                    pairedWorkstations = container.workstationBridgeManager.listWorkstations(),
                    statusBanner = "Connected to workstation '${station.name}'"
                )
            }
        }
    }

    fun removeWorkstation(workstationId: String) {
        container.workstationBridgeManager.removeWorkstation(workstationId)
        val wasActive = _uiState.value.activeWorkstationId == workstationId
        if (wasActive) updateStudioPrefs { it.copy(activeWorkstationId = "") }
        _uiState.update {
            it.copy(
                activeWorkstationId = if (wasActive) "" else it.activeWorkstationId,
                pairedWorkstations = container.workstationBridgeManager.listWorkstations(),
                statusBanner = "Removed paired workstation"
            )
        }
    }

    fun toggleAutomationById(routineId: String, enabled: Boolean) {
        val existing = _uiState.value.automations.firstOrNull {
            it.id == routineId || it.type.name.equals(routineId, ignoreCase = true)
        } ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                AutomationScheduler.toggleRoutine(getApplication(), existing.id, enabled)
            }
            refreshAllState()
            _uiState.update {
                it.copy(statusBanner = "${existing.title}: ${if (enabled) "enabled" else "paused"}")
            }
        }
    }

    fun runAutomationNowById(routineId: String) {
        val existing = _uiState.value.automations.firstOrNull {
            it.id == routineId || it.type.name.equals(routineId, ignoreCase = true)
        } ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                AutomationScheduler.saveAndSchedule(getApplication(), existing.copy(enabled = true))
            }
            refreshAllState()
            _uiState.update { it.copy(statusBanner = "Scheduled '${existing.title}' to run in background") }
        }
    }

    fun toggleAutomationRoutine(routineId: String, enabled: Boolean) = toggleAutomationById(routineId, enabled)

    // --- v1.4.14 Claude Code + Google Antigravity Beginner-to-Latest Helpers ---

    private fun appendSyntheticExchange(userText: String, assistantMarkdown: String, badge: String = "Harness") {
        val tid = _uiState.value.threadId
        val uMsg = ChatMessage(id = "u-${UUID.randomUUID().toString().take(8)}", role = ChatRole.USER, content = userText)
        val aMsg = ChatMessage(id = "a-${UUID.randomUUID().toString().take(8)}", role = ChatRole.ASSISTANT, content = assistantMarkdown, modelLabel = badge)
        val nextMsgs = _uiState.value.messages + uMsg + aMsg
        _uiState.update { it.copy(messages = nextMsgs) }
        viewModelScope.launch(Dispatchers.IO) {
            val latest = container.checkpointStore.getLatestCheckpoint(tid)
            val baseState = latest?.state ?: AgentGraphState(
                threadId = tid,
                traceId = "local-${UUID.randomUUID().toString().take(8)}",
                userPrompt = userText,
                policy = _uiState.value.policy
            )
            container.graphEngine.saveExternalState(
                baseState.copy(
                    messages = baseState.messages + uMsg + aMsg,
                    finalAnswer = assistantMarkdown,
                    status = GraphRunStatus.COMPLETED,
                    currentNode = GraphNodeName.END,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    private fun executeInstantShellPrefix(command: String) {
        val s = _uiState.value
        if (!s.activeProjectTrusted) {
            _uiState.update { it.copy(statusBanner = "Restricted Mode: trust this workspace before running !shell commands.") }
            return
        }
        if (!s.policy.toggles.isEnabled(ToolCategory.TERMINAL) || !s.policy.toggles.isEnabled(ToolCategory.FILES)) {
            _uiState.update { it.copy(statusBanner = "Enable both Terminal and Files permissions to run !shell commands.") }
            return
        }
        val syntheticCall = ToolCallRequest(
            id = "bang-${UUID.randomUUID().toString().take(6)}",
            name = "terminal_exec",
            argumentsJson = """{"command":${kotlinx.serialization.json.JsonPrimitive(command)}}"""
        )
        when (val hookVerdict = container.hookEngine.evaluatePreToolUse(syntheticCall)) {
            is com.localagent.app.core.guardrails.PreHookVerdict.Deny -> {
                _uiState.update { it.copy(statusBanner = "Blocked by hook: ${hookVerdict.reason}") }
                return
            }
            is com.localagent.app.core.guardrails.PreHookVerdict.RequireApproval -> {
                _uiState.update { it.copy(statusBanner = "Command requires interactive approval (${hookVerdict.reason}) — send without `!` so the agent can request approval.") }
                return
            }
            com.localagent.app.core.guardrails.PreHookVerdict.Pass -> Unit
        }

        viewModelScope.launch {
            val (ok, out) = withContext(Dispatchers.IO) {
                container.terminalManager.runCommand(
                    command = command,
                    source = "user",
                    timeoutSec = 20,
                    allowOutsideWorkspace = s.policy.allFilesAccessEnabled
                )
            }
            val redacted = container.hookEngine.redactToolOutput("terminal_exec", out)
            val md = buildString {
                appendLine("```bash")
                appendLine("$ $command")
                if (redacted.isNotBlank()) appendLine(redacted.trimEnd())
                else appendLine("(exit ${if (ok) 0 else 1}, no output)")
                append("```")
            }
            appendSyntheticExchange("!$command", md, badge = "Shell (!)")
        }
    }

    private fun executeInstantMemoryPrefix(
        entry: String,
        target: String,
        topic: String,
        rawUserText: String = "#$entry"
    ) {
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                com.localagent.app.core.skills.UnifiedRulesAndMemoryEngine
                    .saveAutoMemoryNote(container.workspaceDir, entry = entry, target = target, topic = topic)
                    .second
            }
            val displayUserText = resolveInstantMemoryBubbleText(rawUserText, entry)
            _uiState.update { it.copy(statusBanner = msg) }
            appendSyntheticExchange(displayUserText, "> [!TIP]\n> $msg", badge = "Auto-Memory (#)")
            refreshAllState()
        }
    }

    private fun executeMcpPromptSlashCommand(serverId: String, promptName: String, arg: String) {
        if (!_uiState.value.activeProjectTrusted && !serverId.equals("local", ignoreCase = true)) {
            _uiState.update { it.copy(statusBanner = "Restricted Mode: external MCP prompts are paused until workspace is trusted.") }
            return
        }
        viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                container.mcpClientManager.resolvePrompt(serverId, promptName, arg)
            }
            resolved.fold(
                onSuccess = { promptBody ->
                    sendMessage(prompt = promptBody)
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusBanner = "MCP prompt failed: ${err.message}") }
                }
            )
        }
    }

    private fun clearCurrentSessionMessages() {
        val tid = _uiState.value.threadId
        runJob?.cancel()
        _streamingState.value = StreamingUiState()
        _uiState.update {
            it.copy(
                messages = emptyList(),
                currentPlan = null,
                pendingApproval = null,
                pendingQuestion = null,
                activeFocus = "",
                contextUsedTokens = 0,
                statusBanner = "Session context cleared (saved Auto-Memory & workspace files preserved)"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val latest = container.checkpointStore.getLatestCheckpoint(tid)
            if (latest != null) {
                container.graphEngine.saveExternalState(
                    latest.state.copy(
                        messages = emptyList(),
                        plan = null,
                        pendingApproval = null,
                        pendingQuestion = null,
                        pendingToolCalls = emptyList(),
                        activeFocus = "",
                        status = GraphRunStatus.COMPLETED,
                        currentNode = GraphNodeName.END,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private fun runInitBlueprintCommand(arg: String) {
        val overwrite = arg.equals("force", ignoreCase = true) || arg.equals("--overwrite", ignoreCase = true)
        viewModelScope.launch {
            val activeProj = _uiState.value.projects.firstOrNull { it.id == _uiState.value.activeProjectId && !it.isSaf }
            val targetDir = activeProj?.let { File(it.rootPath) } ?: container.workspaceDir
            val (proposal, written) = withContext(Dispatchers.IO) {
                val prop = com.localagent.app.core.skills.UnifiedRulesAndMemoryEngine.buildInitProposal(targetDir)
                val wr = com.localagent.app.core.skills.UnifiedRulesAndMemoryEngine.applyInitProposal(targetDir, overwriteExisting = overwrite)
                prop to wr
            }
            val md = buildString {
                appendLine("### `/init` — Workspace Blueprint (${proposal.projectName})")
                appendLine("- **Detected Stack:** ${proposal.detectedStack.joinToString(", ")}")
                if (written.isNotEmpty()) {
                    appendLine("- **Created / Updated:** ${written.joinToString(", ") { "`$it`" }}")
                }
                val skipped = proposal.drafts.filter { it.existedBefore && it.fileName !in written }
                if (skipped.isNotEmpty()) {
                    appendLine()
                    appendLine("> [!NOTE]")
                    appendLine("> Preserved existing ${skipped.joinToString(", ") { "`${it.fileName}`" }} without overwriting. Run `/init force` to apply the proposed diff below:")
                    skipped.forEach { d ->
                        if (d.unifiedDiff.isNotBlank()) {
                            appendLine()
                            appendLine("```diff")
                            appendLine(d.unifiedDiff)
                            appendLine("```")
                        }
                    }
                }
            }.trimEnd()
            appendSyntheticExchange("/init${if (arg.isNotBlank()) " $arg" else ""}", md, badge = "/init")
            refreshAllState()
        }
    }

    fun selectOutputStyle(styleId: String) {
        val resolved = container.outputStyleEngine.findById(styleId)
        updateStudioPrefs { it.copy(activeOutputStyleId = resolved.id) }
        _uiState.update {
            it.copy(statusBanner = "Output style set to ${resolved.name} — ${resolved.description}")
        }
    }

    private fun handleOutputStyleSlashCommand(arg: String) {
        if (arg.isBlank()) {
            val cur = container.outputStyleEngine.findById(_uiState.value.studioPrefs.activeOutputStyleId)
            val all = container.outputStyleEngine.listStyles()
            val md = buildString {
                appendLine("### `/output-style` — Active: **${cur.name}**")
                appendLine()
                all.forEach { st ->
                    val mark = if (st.id == cur.id) "●" else "○"
                    appendLine("- $mark **`${st.id}`** (${st.name}): ${st.description}")
                }
                appendLine()
                append("Switch anytime with `/output-style <id>` (e.g. `/output-style explanatory`).")
            }
            appendSyntheticExchange("/output-style", md, badge = "/output-style")
            return
        }
        val matched = container.outputStyleEngine.listStyles().firstOrNull {
            it.id.equals(arg, ignoreCase = true) || it.name.equals(arg, ignoreCase = true)
        }
        if (matched != null) {
            selectOutputStyle(matched.id)
        } else {
            _uiState.update {
                it.copy(statusBanner = "Unknown style '$arg'. Try: default, explanatory, learning, concise, proactive")
            }
        }
    }

    private fun runDoctorAuditCommand() {
        viewModelScope.launch {
            val s = _uiState.value
            val report = withContext(Dispatchers.IO) {
                com.localagent.app.core.evals.HarnessDoctor.runAudit(
                    workspaceDir = container.workspaceDir,
                    mcpServers = s.mcpServers,
                    mcpHealth = s.mcpServerHealth,
                    workspaceTrusted = s.activeProjectTrusted
                )
            }
            appendSyntheticExchange("/doctor", report.toMarkdown(), badge = "/doctor")
        }
    }

    private fun runSessionCostCommand() {
        val s = _uiState.value
        val summary = com.localagent.app.core.evals.HarnessDoctor.computeSessionCost(s.messages, s.llmConfig)
        appendSyntheticExchange("/cost", summary.toMarkdown(), badge = "/cost")
    }

    private fun runMemorySlashCommand(arg: String) {
        if (arg.isNotBlank()) {
            executeInstantMemoryPrefix(arg, target = "memory", topic = "")
            return
        }
        viewModelScope.launch {
            val bullets = withContext(Dispatchers.IO) {
                com.localagent.app.core.skills.UnifiedRulesAndMemoryEngine.loadAllMemoryBullets(container.workspaceDir)
            }
            val md = if (bullets.isEmpty()) {
                "> [!NOTE]\n> No Auto-Memory notes saved yet. Type `#<note>` or `#topic:arch <note>` in the chatbox to save instant cross-worktree notes."
            } else {
                buildString {
                    appendLine("### `/memory` — Cross-Worktree Auto-Memory (${bullets.size} notes)")
                    bullets.groupBy({ it.first }, { it.second }).forEach { (src, lines) ->
                        appendLine()
                        appendLine("**`$src`**")
                        lines.take(25).forEach { appendLine(it) }
                    }
                }.trimEnd()
            }
            appendSyntheticExchange("/memory", md, badge = "/memory")
        }
    }

    private fun runScheduleSlashCommand(arg: String) {
        if (arg.isBlank()) {
            val list = container.customScheduleManager.listSchedules()
            val md = if (list.isEmpty()) {
                "No custom `/schedule` timers active. Example: `/schedule 5m Check test status` or `/schedule every 1h Summarize open issues`."
            } else {
                buildString {
                    appendLine("### `/schedule` — Active Sandboxed Schedules (${list.size})")
                    list.forEach { appendLine("- **`${it.id}`** (${it.scheduleSpec}): ${it.prompt}") }
                }
            }
            appendSyntheticExchange("/schedule", md, badge = "/schedule")
            return
        }
        container.customScheduleManager.parseSlashCommandAndAdd(arg).fold(
            onSuccess = { created ->
                _uiState.update {
                    it.copy(
                        customSchedules = container.customScheduleManager.listSchedules(),
                        statusBanner = "Scheduled '${created.title}' (${created.scheduleSpec})"
                    )
                }
                appendSyntheticExchange(
                    "/schedule $arg",
                    "> [!TIP]\n> Scheduled **${created.title}** (`${created.scheduleSpec}`, id `${created.id}`) under `SANDBOXED` read-only background policy.",
                    badge = "/schedule"
                )
            },
            onFailure = { err ->
                _uiState.update { it.copy(statusBanner = err.message ?: "Invalid /schedule syntax") }
            }
        )
    }

    fun readArtifactBody(art: AgentArtifactRecord): String =
        container.artifactManager.readArtifactContent(art)

    fun approveArtifactAndProceed(art: AgentArtifactRecord) {
        val updated = container.artifactManager.markFeedbackResolved(art.threadId, art.id)
        if (updated != null) {
            container.graphEngine.recordThreadArtifact(art.threadId, updated)
            _uiState.update { cur ->
                cur.copy(threadArtifacts = cur.threadArtifacts.map { if (it.id == updated.id) updated else it })
            }
        }
    }

    fun getWorktreeDiffPreview(worktreeId: String): String =
        container.worktreeSandboxManager.inspectChanges(worktreeId).second

    fun mergeSubagentWorktree(worktreeId: String) {
        val tid = _uiState.value.threadId
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.worktreeSandboxManager.mergeIntoParent(worktreeId)
            }
            res.fold(
                onSuccess = { mergedPaths ->
                    val existing = _uiState.value.threadWorktrees.firstOrNull { it.worktreeId == worktreeId }
                    if (existing != null) {
                        val mergedRec = existing.copy(status = "MERGED", modifiedFiles = mergedPaths, updatedAtMs = System.currentTimeMillis())
                        withContext(Dispatchers.IO) { container.graphEngine.recordThreadWorktree(tid, mergedRec) }
                        _uiState.update { cur ->
                            cur.copy(
                                threadWorktrees = cur.threadWorktrees.map { if (it.worktreeId == worktreeId) mergedRec else it },
                                statusBanner = "Merged ${mergedPaths.size} file(s) from worktree '$worktreeId' into workspace"
                            )
                        }
                    }
                    refreshAllState()
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusBanner = "Worktree merge failed: ${err.message}") }
                }
            )
        }
    }

    fun discardSubagentWorktree(worktreeId: String) {
        val tid = _uiState.value.threadId
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                container.worktreeSandboxManager.discardWorktree(worktreeId)
            }
            val existing = _uiState.value.threadWorktrees.firstOrNull { it.worktreeId == worktreeId }
            if (existing != null) {
                val disc = existing.copy(status = "DISCARDED", updatedAtMs = System.currentTimeMillis())
                withContext(Dispatchers.IO) { container.graphEngine.recordThreadWorktree(tid, disc) }
                _uiState.update { cur ->
                    cur.copy(
                        threadWorktrees = cur.threadWorktrees.map { if (it.worktreeId == worktreeId) disc else it },
                        statusBanner = "Discarded isolated worktree '$worktreeId'"
                    )
                }
            }
        }
    }

    fun cancelCustomSchedule(scheduleId: String) {
        container.customScheduleManager.removeSchedule(scheduleId)
        _uiState.update {
            it.copy(
                customSchedules = container.customScheduleManager.listSchedules(),
                statusBanner = "Canceled schedule '$scheduleId'"
            )
        }
    }

    companion object {
        const val SHORTCUT_NEW_CHAT = "com.localagent.app.SHORTCUT_NEW_CHAT"
        const val SHORTCUT_VOICE_ASK = "com.localagent.app.SHORTCUT_VOICE_ASK"
        const val SHORTCUT_QUICK_TERMINAL = "com.localagent.app.SHORTCUT_QUICK_TERMINAL"
    }
}

/**
 * Validates and normalizes a URL before handing it off to Android's external browser (`ACTION_VIEW`).
 * Strictly permits only `http://` and `https://` URLs with a non-blank host and no control/whitespace
 * characters; rejects `javascript:`, `file:`, `content:`, `intent:`, `data:`, `about:blank`, etc.
 */
fun sanitizeExternalHttpUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
    val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http" && scheme != "https") return null
    val host = uri.host?.trim().orEmpty()
    if (host.isBlank()) return null
    return trimmed
}
