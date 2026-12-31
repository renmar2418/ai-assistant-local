package com.pocket.app.core.storage

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PocketMigrationReceipt(
    val version: Int = CURRENT_MIGRATION_VERSION,
    val migratedAtMs: Long = System.currentTimeMillis(),
    val copiedFiles: Int = 0,
    val skippedExisting: Int = 0,
    val cleanedLegacyDirs: Int = 0,
    val notes: List<String> = emptyList()
) {
    companion object {
        const val CURRENT_MIGRATION_VERSION = 1
    }
}

/**
 * Idempotent one-time startup migrator mirroring `.gemini/config/.migrated`.
 *
 * Safely copies legacy `<workspace>/.harness/` files and `<filesDir>/traces/` into
 * `<filesDir>/.pocket/{config, pocket, sandbox}` without overwriting any newer files already
 * present in `.pocket/`. Empty legacy sub-directories are cleaned only after verified copy.
 */
object PocketMigrationManager {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    fun migrateIfNeeded(
        paths: PocketPaths,
        force: Boolean = false
    ): PocketMigrationReceipt {
        paths.ensureLayout()
        if (!force && paths.migratedMarkerFile.exists() && paths.migratedMarkerFile.isFile) {
            val existing = runCatching {
                json.decodeFromString<PocketMigrationReceipt>(paths.migratedMarkerFile.readText(Charsets.UTF_8))
            }.getOrNull()
            if (existing != null && existing.version >= PocketMigrationReceipt.CURRENT_MIGRATION_VERSION) {
                return existing
            }
        }

        var copied = 0
        var skipped = 0
        var cleaned = 0
        val notes = mutableListOf<String>()

        fun copyFileSafe(src: File, dst: File) {
            if (!src.exists() || !src.isFile) return
            if (dst.exists() && dst.length() > 0L) {
                skipped++
                return
            }
            dst.parentFile?.mkdirs()
            runCatching {
                src.copyTo(dst, overwrite = true)
                if (dst.exists() && dst.length() == src.length()) {
                    copied++
                }
            }.onFailure {
                notes += "Failed migrating ${src.name}: ${it.message}"
            }
        }

        fun copyTreeSafe(srcDir: File, dstDir: File, transformName: ((File, File) -> File)? = null) {
            if (!srcDir.exists() || !srcDir.isDirectory) return
            srcDir.walkTopDown().filter { it.isFile }.forEach { srcFile ->
                val rel = srcFile.relativeTo(srcDir).path
                val defaultDst = File(dstDir, rel)
                val target = transformName?.invoke(srcFile, defaultDst) ?: defaultDst
                copyFileSafe(srcFile, target)
            }
        }

        val legacy = paths.legacyHarnessDir
        if (legacy.exists() && legacy.isDirectory) {
            // 1) Config files -> .pocket/config/
            copyFileSafe(File(legacy, "hooks.json"), paths.hooksJsonFile)
            copyFileSafe(File(legacy, "memory.md"), paths.memoryFile)
            copyTreeSafe(File(legacy, "memory"), paths.memoryTopicsDir)
            copyFileSafe(File(legacy, "schedules.json"), paths.schedulesJsonFile)
            copyFileSafe(File(legacy, "workspace_trust.json"), paths.workspaceTrustJsonFile)
            copyFileSafe(File(legacy, "paired_workstations.json"), paths.pairedWorkstationsJsonFile)

            // Skills: migrate flat .harness/skills/<slug>.md -> .pocket/config/skills/<slug>/SKILL.md
            // while preserving nested directories as-is
            val legacySkills = File(legacy, "skills")
            if (legacySkills.exists() && legacySkills.isDirectory) {
                legacySkills.listFiles()?.forEach { entry ->
                    if (entry.isFile && entry.extension.equals("md", ignoreCase = true)) {
                        val slug = PocketPaths.safeSlug(entry.nameWithoutExtension, fallback = "skill")
                        copyFileSafe(entry, File(File(paths.skillsDir, slug), "SKILL.md"))
                    } else if (entry.isDirectory) {
                        copyTreeSafe(entry, File(paths.skillsDir, entry.name))
                    }
                }
            }

            copyTreeSafe(File(legacy, "agents"), paths.agentsDir)
            copyTreeSafe(File(legacy, "personas"), paths.personasDir)
            copyTreeSafe(File(legacy, "output-styles"), paths.outputStylesDir)
            copyTreeSafe(File(legacy, "themes"), paths.themesDir)

            // 2) Runtime files -> .pocket/pocket/
            // Legacy .harness/artifacts/<threadId>/* -> .pocket/pocket/brain/<threadId>/*
            val legacyArtifacts = File(legacy, "artifacts")
            if (legacyArtifacts.exists() && legacyArtifacts.isDirectory) {
                legacyArtifacts.listFiles()?.filter { it.isDirectory }?.forEach { threadDir ->
                    copyTreeSafe(threadDir, paths.brainDir(threadDir.name))
                }
            }

            copyTreeSafe(File(legacy, "snapshots"), paths.snapshotsDir)
            copyTreeSafe(File(legacy, "plans"), paths.plansDir)
            copyTreeSafe(File(legacy, "backups"), paths.backupsDir)
            copyTreeSafe(File(legacy, "scratch"), paths.globalScratchDir)
            copyTreeSafe(File(legacy, "bin"), paths.binDir)

            // Legacy attachments -> .pocket/pocket/brain/default/.user_uploaded/
            val legacyAttachments = File(legacy, "attachments")
            if (legacyAttachments.exists() && legacyAttachments.isDirectory) {
                copyTreeSafe(legacyAttachments, paths.brainUploadsDir("default"))
            }

            // 3) Sandbox files -> .pocket/sandbox/
            copyTreeSafe(File(legacy, "worktrees"), paths.worktreesDir)

            // Clean only empty directories inside legacy .harness/ (non-destructive fallback preserved)
            val emptyLegacyDirs = legacy.walkBottomUp().filter { it.isDirectory && it != legacy }.toList()
            emptyLegacyDirs.forEach { dir ->
                if (dir.listFiles().isNullOrEmpty() && dir.delete()) {
                    cleaned++
                }
            }
        }

        // 4) Legacy <filesDir>/traces/ -> .pocket/pocket/traces/
        if (paths.legacyTracesDir.exists() && paths.legacyTracesDir.isDirectory &&
            paths.legacyTracesDir.canonicalPath != paths.tracesDir.canonicalPath
        ) {
            copyTreeSafe(paths.legacyTracesDir, paths.tracesDir)
        }

        val receipt = PocketMigrationReceipt(
            version = PocketMigrationReceipt.CURRENT_MIGRATION_VERSION,
            migratedAtMs = System.currentTimeMillis(),
            copiedFiles = copied,
            skippedExisting = skipped,
            cleanedLegacyDirs = cleaned,
            notes = notes
        )
        runCatching {
            paths.migratedMarkerFile.parentFile?.mkdirs()
            paths.migratedMarkerFile.writeText(json.encodeToString(receipt), Charsets.UTF_8)
        }
        return receipt
    }
}
