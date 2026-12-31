package com.pocket.app.core.guardrails

import com.pocket.app.core.model.ProjectFolder
import com.pocket.app.core.storage.PocketPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class WorkspaceTrustRegistry(
    val trustedProjectIds: Set<String> = emptySet(),
    val restrictedProjectIds: Set<String> = emptySet(),
    val reviewedPluginIds: Set<String> = emptySet(),
    val pausedPluginIds: Set<String> = emptySet()
)

data class HookInspectionSummary(
    val sourcePath: String,
    val hookSummaries: List<String>
)

/**
 * Antigravity v2.43.0 Workspace Trust & Plugin Hook Review Manager:
 * - In-app created workspace projects (`isSaf == false` and not explicitly marked restricted/imported)
 *   are trusted automatically.
 * - External Android SAF folders (`saf://...`) and imported/cloned folders open in Restricted Mode
 *   until explicitly trusted by the user.
 * - Restricted Mode blocks repo-level hooks, repo MCP servers, custom agents, and executable plugin hooks.
 * - Synced/imported plugins with executable hooks display a "Needs review" state until reviewed & approved.
 */
class WorkspaceTrustManager(
    private val workspaceDir: File,
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val trustFile = pocketPaths.workspaceTrustJsonFile
    private val legacyTrustFile = File(workspaceDir, ".harness/workspace_trust.json")

    @Volatile
    private var cachedRegistry: WorkspaceTrustRegistry = loadRegistry()

    private fun loadRegistry(): WorkspaceTrustRegistry {
        val src = when {
            trustFile.exists() && trustFile.isFile -> trustFile
            legacyTrustFile.exists() && legacyTrustFile.isFile -> legacyTrustFile
            else -> return WorkspaceTrustRegistry()
        }
        return runCatching {
            json.decodeFromString<WorkspaceTrustRegistry>(src.readText(Charsets.UTF_8))
        }.getOrDefault(WorkspaceTrustRegistry())
    }

    private fun persist(next: WorkspaceTrustRegistry) {
        cachedRegistry = next
        runCatching {
            trustFile.parentFile?.mkdirs()
            trustFile.writeText(json.encodeToString(next), Charsets.UTF_8)
        }
    }

    fun isProjectTrusted(project: ProjectFolder?): Boolean {
        if (project == null) return true
        val reg = cachedRegistry
        if (project.id in reg.trustedProjectIds) return true
        if (project.id in reg.restrictedProjectIds) return false
        project.trusted?.let { return it }
        // Default policy: external SAF folders open in Restricted Mode; internal app-created projects are trusted.
        return !project.isSaf
    }

    fun markProjectRestricted(projectId: String) {
        val cur = cachedRegistry
        persist(
            cur.copy(
                trustedProjectIds = cur.trustedProjectIds - projectId,
                restrictedProjectIds = cur.restrictedProjectIds + projectId
            )
        )
    }

    fun trustProject(projectId: String) {
        val cur = cachedRegistry
        persist(
            cur.copy(
                trustedProjectIds = cur.trustedProjectIds + projectId,
                restrictedProjectIds = cur.restrictedProjectIds - projectId
            )
        )
        GuardrailsEngine.recordSecurityEvent(
            category = "WORKSPACE_TRUST",
            toolName = "workspace_trust",
            summary = "User explicitly trusted workspace project '$projectId'"
        )
    }

    fun revokeProjectTrust(projectId: String) {
        markProjectRestricted(projectId)
        GuardrailsEngine.recordSecurityEvent(
            category = "WORKSPACE_RESTRICT",
            toolName = "workspace_trust",
            summary = "Workspace project '$projectId' moved to Restricted Mode"
        )
    }

    fun markPluginNeedsReview(pluginId: String) {
        val cur = cachedRegistry
        if (pluginId in cur.reviewedPluginIds) return
        persist(cur.copy(pausedPluginIds = cur.pausedPluginIds + pluginId))
    }

    fun approvePluginAfterReview(pluginId: String) {
        val cur = cachedRegistry
        persist(
            cur.copy(
                pausedPluginIds = cur.pausedPluginIds - pluginId,
                reviewedPluginIds = cur.reviewedPluginIds + pluginId
            )
        )
    }

    fun isPluginPendingReview(pluginId: String): Boolean =
        pluginId in cachedRegistry.pausedPluginIds && pluginId !in cachedRegistry.reviewedPluginIds

    fun pausedPlugins(): Set<String> = cachedRegistry.pausedPluginIds - cachedRegistry.reviewedPluginIds

    fun inspectProjectHooks(projectDir: File?): HookInspectionSummary {
        if (projectDir == null || !projectDir.exists()) {
            return HookInspectionSummary("", emptyList())
        }
        val hooksFile = File(projectDir, ".harness/hooks.json")
        if (!hooksFile.exists() || !hooksFile.isFile) {
            return HookInspectionSummary(hooksFile.absolutePath, emptyList())
        }
        val raw = runCatching { hooksFile.readText(Charsets.UTF_8) }.getOrDefault("")
        val parsed = runCatching { json.decodeFromString<HarnessHooksConfig>(raw) }.getOrNull()
        val summaries = buildList {
            parsed?.preToolUse?.forEach { h ->
                add("[PreToolUse] ${h.id} (${h.action}) -> tool=${h.toolPattern}" +
                    if (h.argContainsRegex.isNotBlank()) " args~/${h.argContainsRegex}/" else "")
            }
            parsed?.postToolUse?.forEach { h ->
                add("[PostToolUse] ${h.id} (${h.type}) -> tool=${h.toolPattern}")
            }
            parsed?.onStop?.forEach { h ->
                add("[OnStop] ${h.id} (${h.type})")
            }
        }
        return HookInspectionSummary(
            sourcePath = hooksFile.absolutePath,
            hookSummaries = summaries
        )
    }
}
