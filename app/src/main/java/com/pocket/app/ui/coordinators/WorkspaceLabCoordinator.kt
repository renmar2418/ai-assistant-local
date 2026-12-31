package com.pocket.app.ui.coordinators

import com.pocket.app.core.guardrails.GuardrailsEngine
import com.pocket.app.core.llm.*
import com.pocket.app.core.model.*
import com.pocket.app.core.runtime.AutomationScheduler
import com.pocket.app.core.runtime.ScheduledAutomationConfig
import com.pocket.app.core.skills.CustomAgentSpec
import com.pocket.app.core.skills.HarnessSkill
import com.pocket.app.core.skills.StudioPersona
import com.pocket.app.core.storage.StorageHealthStats
import com.pocket.app.core.tools.SafFolderGrant
import com.pocket.app.core.tools.UnifiedFileEntry
import com.pocket.app.ui.AppContainer
import com.pocket.app.ui.BookmarkedMessage
import com.pocket.app.ui.theme.ThemePreference

data class AppStateSnapshot(
    val llmConfig: LlmConfig,
    val cloudProfiles: List<SavedCloudProfile>,
    val selectableModels: List<SelectableModelTarget>,
    val roleRouting: ModelRoleRoutingConfig,
    val providerHealth: Map<String, ProviderHealthStats>,
    val workspaceEntries: List<UnifiedFileEntry>,
    val safGrants: List<SafFolderGrant>,
    val allFilesPermissionGranted: Boolean,
    val ragDocs: List<RagDocumentRecord>,
    val ragCollections: List<String>,
    val automations: List<ScheduledAutomationConfig>,
    val notes: List<NoteRecord>,
    val tasks: List<TaskRecord>,
    val mcpServers: List<McpServerConfig>,
    val traces: List<TraceSpan>,
    val githubDefaultRepo: String,
    val githubPatSet: Boolean,
    val themePreference: ThemePreference,
    val resumableThreads: List<CheckpointRecord>,
    val allThreads: List<CheckpointRecord>,
    val threadMetadata: Map<String, ThreadMetadata>,
    val projects: List<ProjectFolder>,
    val availableSkills: List<HarnessSkill>,
    val availablePersonas: List<StudioPersona>,
    val activePersonaId: String,
    val customAgents: List<CustomAgentSpec>,
    val bookmarks: List<BookmarkedMessage>,
    val securityAuditEvents: List<SecurityAuditEvent>,
    val threadSnapshots: List<FileRollbackSnapshot>,
    val storageHealth: StorageHealthStats?,
    val snapshotDiskBytes: Long,
    val keystoreHardwareBacked: Boolean
)

/**
 * Focused IO coordinator extracted from MainViewModel (Wave 2 v1.4.7):
 * Performs a single deduplicated background snapshot load on Dispatchers.IO (calling
 * listThreads(), listThreadMetadata(), and listSavedCloudProfiles() ONCE instead of twice!)
 * plus async Notes/Tasks/RAG/Workspace mutations.
 */
class WorkspaceLabCoordinator(
    private val container: AppContainer
) {
    fun loadFullSnapshot(currentThreadId: String, allFilesAccessEnabled: Boolean): AppStateSnapshot {
        val entries = container.fileAccessManager.listEntries(".", allFilesAccessEnabled).getOrDefault(emptyList())
        val cfg = container.currentLlmConfig
        val cloudProfiles = container.listSavedCloudProfiles()
        val selectableModels = container.listSelectableModelTargets(
            activeConfig = cfg,
            preloadedCloudProfiles = cloudProfiles
        )
        val allRawThreads = container.graphEngine.listThreads()
        val meta = container.listThreadMetadata()
        val resumable = allRawThreads.filter {
            it.status == GraphRunStatus.WAITING_APPROVAL || it.status == GraphRunStatus.RUNNING
        }
        val sortedAll = allRawThreads
            .sortedWith(
                compareByDescending<CheckpointRecord> { meta[it.threadId]?.pinned == true }
                    .thenByDescending { it.updatedAtMs }
            )
            .take(100)
        val projects = container.listProjects()

        return AppStateSnapshot(
            llmConfig = cfg,
            cloudProfiles = cloudProfiles,
            selectableModels = selectableModels,
            roleRouting = container.loadRoleRoutingConfig(),
            providerHealth = container.providerHealthTracker.snapshot(),
            workspaceEntries = entries,
            safGrants = container.fileAccessManager.listSafGrants(),
            allFilesPermissionGranted = container.fileAccessManager.isAllFilesAccessGranted(),
            ragDocs = container.ragEngine.listDocuments(),
            ragCollections = container.ragEngine.listCollections(),
            automations = AutomationScheduler.listRoutines(container.context),
            notes = container.notesTasksStore.listNotes(),
            tasks = container.notesTasksStore.listTasks(),
            mcpServers = container.mcpServerConfigStore.listServers(),
            traces = container.traceStore.listSpans(limit = 120),
            githubDefaultRepo = container.getGitHubDefaultRepo(),
            githubPatSet = !container.getGitHubPat().isNullOrBlank(),
            themePreference = container.getThemePreference(),
            resumableThreads = resumable,
            allThreads = sortedAll,
            threadMetadata = meta,
            projects = projects,
            availableSkills = container.skillEngine.listSkills(),
            availablePersonas = container.personaEngine.listPersonas(),
            activePersonaId = container.getActivePersonaId(),
            customAgents = container.customAgentRegistry.listAgents(),
            bookmarks = container.listBookmarks(),
            securityAuditEvents = GuardrailsEngine.recentSecurityEvents(limit = 50),
            threadSnapshots = container.graphEngine.listThreadSnapshots(currentThreadId),
            storageHealth = runCatching { container.checkpointStore.getStorageHealthStats() }.getOrNull(),
            snapshotDiskBytes = container.computeSnapshotsDiskBytes(),
            keystoreHardwareBacked = container.isHardwareKeystoreActive()
        )
    }

    fun toggleTaskDone(task: TaskRecord): TaskRecord {
        val updated = task.copy(completed = !task.completed)
        container.notesTasksStore.upsertTask(updated)
        return updated
    }

    fun deleteTask(id: String) = container.notesTasksStore.deleteTask(id)
    fun deleteNote(id: String) = container.notesTasksStore.deleteNote(id)
}
