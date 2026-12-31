package com.pocket.app.core.storage

import java.io.File
import java.util.Locale

/**
 * Central filesystem layout mirroring Antigravity's `.gemini/{config, antigravity, sandbox}`
 * architecture on Android inside `<filesDir>/.pocket/{config, pocket, sandbox}`:
 *
 * - `.pocket/config/`  — Portable user configuration (`config.json`, `mcp_config.json`, `skills/`,
 *                         `plugins/`, `projects/`, `agents/`, `personas/`, `output-styles/`,
 *                         `themes/`, `hooks.json`, `memory.md`, `memory/`, `schedules.json`,
 *                         `workspace_trust.json`, `paired_workstations.json`)
 * - `.pocket/pocket/`  — Runtime app data (`brain/<threadId>/`, `mcp/<server>/`, `media_cas/cas/`,
 *                         `builtin/`, `plugin_data/<id>/`, `cache/marketplaces/`, `annotations/`,
 *                         `crashes/`, `persistent_terminals/`, `snapshots/`, `plans/`, `backups/`,
 *                         `traces/`, `scratch/`, `bin/`)
 * - `.pocket/sandbox/` — Isolated execution sandboxes (`worktrees/`, `exec/`)
 *
 * User coding/project files remain cleanly separated in `<filesDir>/workspace/` (while still
 * supporting project-level `.agents/`, `.claude/`, and `.harness/` overrides).
 */
class PocketPaths(
    val filesDir: File,
    val workspaceDir: File = File(filesDir, "workspace")
) {
    val rootDir: File = File(filesDir, POCKET_ROOT_DIR_NAME)

    // --- Top-level 3-folder mirror: config/, pocket/, sandbox/ ---
    val configDir: File = File(rootDir, "config")
    val runtimeDir: File = File(rootDir, "pocket")
    val sandboxDir: File = File(rootDir, "sandbox")

    // --- config/ (portable user configuration; secrets remain in Android Keystore) ---
    val migratedMarkerFile: File = File(configDir, ".migrated")
    val configJsonFile: File = File(configDir, "config.json")
    val mcpConfigJsonFile: File = File(configDir, "mcp_config.json")
    val hooksJsonFile: File = File(configDir, "hooks.json")
    val memoryFile: File = File(configDir, "memory.md")
    val memoryTopicsDir: File = File(configDir, "memory")
    val schedulesJsonFile: File = File(configDir, "schedules.json")
    val workspaceTrustJsonFile: File = File(configDir, "workspace_trust.json")
    val pairedWorkstationsJsonFile: File = File(configDir, "paired_workstations.json")
    val skillsDir: File = File(configDir, "skills")
    val pluginsDir: File = File(configDir, "plugins")
    val projectsDir: File = File(configDir, "projects")
    val agentsDir: File = File(configDir, "agents")
    val personasDir: File = File(configDir, "personas")
    val outputStylesDir: File = File(configDir, "output-styles")
    val themesDir: File = File(configDir, "themes")

    // --- pocket/ (runtime app data — Android equivalent of .gemini/antigravity/) ---
    val brainRootDir: File = File(runtimeDir, "brain")
    val mcpSchemasDir: File = File(runtimeDir, "mcp")
    val mediaCasRootDir: File = File(runtimeDir, "media_cas")
    val mediaCasObjectsDir: File = File(mediaCasRootDir, "cas")
    val builtinDir: File = File(runtimeDir, "builtin")
    val builtinSkillsDir: File = File(builtinDir, "skills")
    val builtinPluginsDir: File = File(builtinDir, "plugins")
    val builtinManifestFile: File = File(builtinDir, ".manifest")
    val builtinChecksumFile: File = File(builtinDir, ".checksum")
    val pluginDataDir: File = File(runtimeDir, "plugin_data")
    val cacheDir: File = File(runtimeDir, "cache")
    val marketplaceCacheDir: File = File(cacheDir, "marketplaces")
    val annotationsDir: File = File(runtimeDir, "annotations")
    val crashesDir: File = File(runtimeDir, "crashes")
    val persistentTerminalsDir: File = File(runtimeDir, "persistent_terminals")
    val snapshotsDir: File = File(runtimeDir, "snapshots")
    val plansDir: File = File(runtimeDir, "plans")
    val backupsDir: File = File(runtimeDir, "backups")
    val tracesDir: File = File(runtimeDir, "traces")
    val globalScratchDir: File = File(runtimeDir, "scratch")
    val binDir: File = File(runtimeDir, "bin")

    // --- sandbox/ (isolated worktrees & execution sandboxes) ---
    val worktreesDir: File = File(sandboxDir, "worktrees")
    val execSandboxDir: File = File(sandboxDir, "exec")

    // --- Legacy locations (kept for migration & backward-compatible fallback reads) ---
    val legacyHarnessDir: File = File(workspaceDir, ".harness")
    val legacyTracesDir: File = File(filesDir, "traces")

    fun ensureLayout(): PocketPaths {
        val requiredDirs = listOf(
            workspaceDir,
            rootDir,
            configDir,
            runtimeDir,
            sandboxDir,
            memoryTopicsDir,
            skillsDir,
            pluginsDir,
            projectsDir,
            agentsDir,
            personasDir,
            outputStylesDir,
            themesDir,
            brainRootDir,
            mcpSchemasDir,
            mediaCasObjectsDir,
            builtinSkillsDir,
            builtinPluginsDir,
            pluginDataDir,
            marketplaceCacheDir,
            annotationsDir,
            crashesDir,
            persistentTerminalsDir,
            snapshotsDir,
            plansDir,
            backupsDir,
            tracesDir,
            globalScratchDir,
            binDir,
            worktreesDir,
            execSandboxDir
        )
        requiredDirs.forEach { dir -> runCatching { dir.mkdirs() } }
        return this
    }

    fun brainDir(threadId: String): File =
        File(brainRootDir, safeSlug(threadId, fallback = "default")).apply { mkdirs() }

    fun brainScratchDir(threadId: String): File =
        File(brainDir(threadId), "scratch").apply { mkdirs() }

    fun brainUploadsDir(threadId: String): File =
        File(brainDir(threadId), ".user_uploaded").apply { mkdirs() }

    fun brainBrowserUploadsDir(threadId: String): File =
        File(brainDir(threadId), "browser_sandbox/uploads").apply { mkdirs() }

    fun brainBrowserReferencesDir(threadId: String): File =
        File(brainDir(threadId), "browser_sandbox/references").apply { mkdirs() }

    fun brainSystemDir(threadId: String): File =
        File(brainDir(threadId), ".system_generated").apply { mkdirs() }

    fun brainLogsDir(threadId: String): File =
        File(brainSystemDir(threadId), "logs").apply { mkdirs() }

    fun brainStepsDir(threadId: String): File =
        File(brainSystemDir(threadId), "steps").apply { mkdirs() }

    fun brainMessagesDir(threadId: String): File =
        File(brainSystemDir(threadId), "messages").apply { mkdirs() }

    fun brainTasksDir(threadId: String): File =
        File(brainSystemDir(threadId), "tasks").apply { mkdirs() }

    fun mcpServerSchemaDir(serverId: String): File =
        File(mcpSchemasDir, safeSlug(serverId, fallback = "server")).apply { mkdirs() }

    fun pluginDir(pluginId: String): File =
        File(pluginsDir, safeSlug(pluginId, fallback = "plugin"))

    fun pluginDataDirFor(pluginId: String): File =
        File(pluginDataDir, safeSlug(pluginId, fallback = "plugin")).apply { mkdirs() }

    fun projectFile(projectId: String): File =
        File(projectsDir, "${safeSlug(projectId, fallback = "project")}.json")

    fun annotationFile(threadId: String): File =
        File(annotationsDir, "${safeSlug(threadId, fallback = "default")}.json")

    fun persistentTerminalFile(sessionId: String): File =
        File(persistentTerminalsDir, "${safeSlug(sessionId, fallback = "main")}.json")

    fun snapshotThreadDir(threadId: String): File =
        File(snapshotsDir, safeSlug(threadId, fallback = "default")).apply { mkdirs() }

    /**
     * Converts a file inside `.pocket/` into a canonical virtual path (`.pocket/...`) for
     * agent tools, UI breadcrumbs, and prompt references.
     */
    fun toVirtualPath(file: File): String? {
        val rootCanon = runCatching { rootDir.canonicalFile }.getOrNull() ?: return null
        val targetCanon = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (targetCanon.path == rootCanon.path) return POCKET_ROOT_DIR_NAME
        if (!targetCanon.path.startsWith(rootCanon.path + File.separator)) return null
        val rel = targetCanon.relativeTo(rootCanon).path.replace('\\', '/')
        return "$POCKET_ROOT_DIR_NAME/$rel"
    }

    companion object {
        const val POCKET_ROOT_DIR_NAME = ".pocket"

        /**
         * Derives a [PocketPaths] instance for any workspace root.
         * - When [workspaceDir] is `<filesDir>/workspace` (normal Android app layout), places
         *   `.pocket` as a sibling at `<filesDir>/.pocket`.
         * - When running unit tests with an arbitrary temp directory, places `.pocket` inside
         *   `workspaceDir.parentFile` if named `"workspace"`, otherwise inside `File(workspaceDir, ".pocket_root")`
         *   sibling or `workspaceDir.parentFile` safely.
         */
        fun forWorkspace(workspaceDir: File): PocketPaths {
            val canon = runCatching { workspaceDir.canonicalFile }.getOrElse { workspaceDir }
            return if (canon.name.equals("workspace", ignoreCase = true) && canon.parentFile != null) {
                PocketPaths(filesDir = canon.parentFile!!, workspaceDir = canon)
            } else {
                // Unit test / standalone directory: keep `.pocket` neatly isolated inside the dir
                PocketPaths(filesDir = canon, workspaceDir = canon)
            }
        }

        fun safeSlug(raw: String, fallback: String = "default", maxLen: Int = 56): String {
            val cleaned = raw.trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9._-]+"), "_")
                .trim('_', '.')
                .take(maxLen)
            return cleaned.ifBlank { fallback }
        }
    }
}
