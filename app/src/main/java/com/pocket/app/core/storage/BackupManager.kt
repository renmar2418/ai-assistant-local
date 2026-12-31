package com.pocket.app.core.storage

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupSummary(
    val archiveFile: File,
    val includedEntries: Int,
    val totalBytes: Long,
    val secretsExcluded: Boolean = true
)

data class RestoreSummary(
    val restoredEntries: Int,
    val skippedUnsafeEntries: Int
)

/**
 * Wave 3 Portable Backup & Restore Manager (v1.4.8):
 * Exports and imports `.zip` archives containing workspace `.harness/` files
 * (memory, skills, personas, agents, hooks), non-secret metadata, and optional SQLite DB snapshot.
 * Raw API keys and Android Keystore secrets are EXPLICITLY EXCLUDED for safe portability.
 */
object BackupManager {
    private val ALLOWED_HARNESS_FILES = setOf(
        "AGENTS.md",
        ".harness/memory.md",
        ".harness/hooks.json"
    )
    private val ALLOWED_HARNESS_DIRS = listOf(
        ".harness/skills",
        ".harness/personas",
        ".harness/agents"
    )
    private val ALLOWED_POCKET_CONFIG_FILES = setOf(
        "config.json",
        "mcp_config.json",
        "hooks.json",
        "memory.md",
        "schedules.json",
        "workspace_trust.json",
        "paired_workstations.json"
    )
    private val ALLOWED_POCKET_CONFIG_DIRS = listOf(
        "skills",
        "plugins",
        "projects",
        "agents",
        "personas",
        "output-styles",
        "themes",
        "memory"
    )
    private const val MAX_ENTRY_BYTES = 16L * 1024L * 1024L

    fun exportBackupZip(
        workspaceDir: File,
        destZipFile: File,
        sqliteDbFile: File? = null,
        nonSecretSettingsJson: String? = null,
        pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
    ): Result<BackupSummary> = runCatching {
        destZipFile.parentFile?.mkdirs()
        var entryCount = 0
        ZipOutputStream(FileOutputStream(destZipFile)).use { zos ->
            // 1) Export `.pocket/config/` portable config (never raw API keys or secrets!)
            val cfgDir = pocketPaths.configDir
            if (cfgDir.exists() && cfgDir.isDirectory) {
                for (rel in ALLOWED_POCKET_CONFIG_FILES) {
                    val f = File(cfgDir, rel)
                    if (f.exists() && f.isFile) {
                        writeFileEntry(zos, "pocket/config/$rel", f)
                        entryCount++
                    }
                }
                for (dirRel in ALLOWED_POCKET_CONFIG_DIRS) {
                    val dir = File(cfgDir, dirRel)
                    if (dir.exists() && dir.isDirectory) {
                        dir.walkTopDown().filter { it.isFile }.forEach { f ->
                            val rel = f.relativeTo(cfgDir).path.replace('\\', '/')
                            if (!rel.lowercase().contains("secret") && !rel.lowercase().endsWith(".env")) {
                                writeFileEntry(zos, "pocket/config/$rel", f)
                                entryCount++
                            }
                        }
                    }
                }
            }

            // 2) Export workspace AGENTS.md & any legacy `.harness/` overrides
            for (rel in ALLOWED_HARNESS_FILES) {
                val f = File(workspaceDir, rel)
                if (f.exists() && f.isFile) {
                    writeFileEntry(zos, "workspace/$rel", f)
                    entryCount++
                }
            }
            for (dirRel in ALLOWED_HARNESS_DIRS) {
                val dir = File(workspaceDir, dirRel)
                if (dir.exists() && dir.isDirectory) {
                    dir.walkTopDown().filter { it.isFile }.forEach { f ->
                        val rel = f.relativeTo(workspaceDir).path.replace('\\', '/')
                        writeFileEntry(zos, "workspace/$rel", f)
                        entryCount++
                    }
                }
            }

            // 2) Export non-secret app settings metadata (never raw API keys!)
            if (!nonSecretSettingsJson.isNullOrBlank()) {
                zos.putNextEntry(ZipEntry("settings/non_secret_settings.json"))
                zos.write(nonSecretSettingsJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                entryCount++
            }

            // 3) Export SQLite DB file if present & readable
            if (sqliteDbFile != null && sqliteDbFile.exists() && sqliteDbFile.isFile) {
                writeFileEntry(zos, "db/local_agent.db", sqliteDbFile)
                entryCount++
            }
        }
        BackupSummary(
            archiveFile = destZipFile,
            includedEntries = entryCount,
            totalBytes = destZipFile.length(),
            secretsExcluded = true
        )
    }

    fun restoreBackupZip(
        sourceZipFile: File,
        workspaceDir: File,
        sqliteDbFile: File? = null,
        onNonSecretSettingsJson: ((String) -> Unit)? = null,
        pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
    ): Result<RestoreSummary> = runCatching {
        require(sourceZipFile.exists() && sourceZipFile.isFile) { "Backup archive not found: ${sourceZipFile.name}" }
        val wsCanon = workspaceDir.canonicalFile
        val pocketConfigCanon = pocketPaths.configDir.apply { mkdirs() }.canonicalFile
        var restored = 0
        var skipped = 0

        ZipInputStream(FileInputStream(sourceZipFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.replace('\\', '/')
                if (entry.isDirectory || name.contains("..") || name.startsWith("/")) {
                    if (!entry.isDirectory) skipped++
                    zis.closeEntry()
                    entry = zis.nextEntry
                    continue
                }
                when {
                    name.startsWith("pocket/config/") -> {
                        val rel = name.removePrefix("pocket/config/")
                        val target = File(pocketConfigCanon, rel).canonicalFile
                        if (target.path.startsWith(pocketConfigCanon.path + File.separator)) {
                            val bytes = readEntryBounded(zis)
                            if (bytes != null) {
                                target.parentFile?.mkdirs()
                                target.writeBytes(bytes)
                                restored++
                            } else skipped++
                        } else {
                            skipped++
                        }
                    }
                    name.startsWith("workspace/") -> {
                        val rel = name.removePrefix("workspace/")
                        val target = File(wsCanon, rel).canonicalFile
                        if (target.path.startsWith(wsCanon.path + File.separator)) {
                            val bytes = readEntryBounded(zis)
                            if (bytes != null) {
                                target.parentFile?.mkdirs()
                                target.writeBytes(bytes)
                                restored++
                            } else skipped++
                        } else {
                            skipped++
                        }
                    }
                    name == "settings/non_secret_settings.json" && onNonSecretSettingsJson != null -> {
                        val bytes = readEntryBounded(zis)
                        if (bytes != null) {
                            onNonSecretSettingsJson(String(bytes, Charsets.UTF_8))
                            restored++
                        } else skipped++
                    }
                    name == "db/local_agent.db" && sqliteDbFile != null -> {
                        val bytes = readEntryBounded(zis)
                        if (bytes != null) {
                            sqliteDbFile.parentFile?.mkdirs()
                            sqliteDbFile.writeBytes(bytes)
                            restored++
                        } else skipped++
                    }
                    else -> skipped++
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        RestoreSummary(restoredEntries = restored, skippedUnsafeEntries = skipped)
    }

    private fun writeFileEntry(zos: ZipOutputStream, entryName: String, file: File) {
        zos.putNextEntry(ZipEntry(entryName))
        FileInputStream(file).use { input -> input.copyTo(zos) }
        zos.closeEntry()
    }

    private fun readEntryBounded(zis: ZipInputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = zis.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_ENTRY_BYTES) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
