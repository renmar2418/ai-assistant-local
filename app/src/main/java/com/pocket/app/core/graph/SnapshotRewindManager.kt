package com.pocket.app.core.graph

import com.pocket.app.core.model.FileRollbackSnapshot
import com.pocket.app.core.model.PermissionPolicy
import com.pocket.app.core.model.ToolCallRequest
import com.pocket.app.core.storage.PocketPaths
import com.pocket.app.core.tools.FileAccessManager
import com.pocket.app.core.tools.UnifiedDiffGenerator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

/**
 * Extracted from AgentGraphEngine (Wave 2 v1.4.7 monolith decomposition):
 * Handles disk-offloaded pre-edit snapshots (`.harness/snapshots/<threadId>/`),
 * child subagent snapshot adoption, unified diff previews, single-file restores,
 * and batch rollback during `/rewind`.
 */
class SnapshotRewindManager(
    private val workspaceDir: File? = null,
    private val fileAccessManager: FileAccessManager? = null,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
    private val pocketPaths: PocketPaths? = (workspaceDir ?: fileAccessManager?.workspaceDir)?.let { PocketPaths.forWorkspace(it) }
) {
    fun safeThreadDirName(threadId: String): String =
        PocketPaths.safeSlug(threadId, fallback = "default", maxLen = 64)

    fun snapshotDirForThread(threadId: String): File? {
        pocketPaths?.let { return File(it.snapshotsDir, safeThreadDirName(threadId)) }
        val root = workspaceDir ?: fileAccessManager?.workspaceDir ?: return null
        return File(root, ".harness/snapshots/${safeThreadDirName(threadId)}")
    }

    fun deleteThreadSnapshots(threadId: String) {
        runCatching { snapshotDirForThread(threadId)?.deleteRecursively() }
    }

    fun adoptChildSnapshots(
        parentThreadId: String,
        snapshots: List<FileRollbackSnapshot>,
        turnUserMessageId: String = ""
    ): List<FileRollbackSnapshot> {
        if (snapshots.isEmpty()) return emptyList()
        val targetDir = snapshotDirForThread(parentThreadId)
        val root = workspaceDir ?: fileAccessManager?.workspaceDir
        return snapshots.map { snap ->
            var adoptedPath = snap.snapshotFilePath
            if (snap.previousContent == null && !snap.snapshotFilePath.isNullOrBlank() && targetDir != null) {
                val srcFile = resolveSnapshotBackupFile(snap.snapshotFilePath)
                if (srcFile != null && srcFile.exists() && srcFile.isFile) {
                    runCatching {
                        targetDir.mkdirs()
                        val dstFile = File(targetDir, "${snap.id}.bak")
                        if (srcFile.canonicalFile != dstFile.canonicalFile) {
                            srcFile.copyTo(dstFile, overwrite = true)
                        }
                        adoptedPath = relativizeSnapshotFile(dstFile, root)
                    }
                }
            }
            snap.copy(
                snapshotFilePath = adoptedPath,
                turnUserMessageId = if (turnUserMessageId.isNotBlank()) turnUserMessageId else snap.turnUserMessageId
            )
        }
    }

    fun captureBeforeMutation(
        threadId: String,
        call: ToolCallRequest,
        policy: PermissionPolicy,
        turnUserMessageId: String
    ): FileRollbackSnapshot? {
        val fm = fileAccessManager ?: return null
        if (call.name !in setOf("file_edit", "file_write", "file_delete")) return null
        val path = runCatching {
            json.parseToJsonElement(call.argumentsJson).jsonObject["path"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null

        val file = fm.resolveLocalFile(path, policy.allFilesAccessEnabled).getOrNull() ?: return null
        val existed = file.exists() && file.isFile
        val snapId = "snap-${UUID.randomUUID().toString().take(8)}"
        val relPath = fm.relativizeIfWorkspace(file)

        if (!existed) {
            return FileRollbackSnapshot(
                id = snapId,
                path = relPath,
                existedBefore = false,
                previousContent = null,
                turnUserMessageId = turnUserMessageId
            )
        }

        if (file.length() > AgentGraphEngine.MAX_SNAPSHOT_BYTES) {
            return FileRollbackSnapshot(
                id = snapId,
                path = relPath,
                existedBefore = true,
                previousContent = null,
                turnUserMessageId = turnUserMessageId,
                snapshotFilePath = null,
                skippedReason = "File exceeds 512 KB rollback snapshot limit"
            )
        }

        val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            ?: return FileRollbackSnapshot(
                id = snapId,
                path = relPath,
                existedBefore = true,
                previousContent = null,
                turnUserMessageId = turnUserMessageId,
                skippedReason = "Unable to read pre-edit file content"
            )

        val snapDir = snapshotDirForThread(threadId)
        val root = workspaceDir ?: fm.workspaceDir
        val offloadedPath = if (snapDir != null) {
            runCatching {
                snapDir.mkdirs()
                val bakFile = File(snapDir, "$snapId.bak")
                bakFile.writeText(content, Charsets.UTF_8)
                relativizeSnapshotFile(bakFile, root)
            }.getOrNull()
        } else null

        return FileRollbackSnapshot(
            id = snapId,
            path = relPath,
            existedBefore = true,
            previousContent = if (offloadedPath != null) null else content,
            turnUserMessageId = turnUserMessageId,
            snapshotFilePath = offloadedPath
        )
    }

    fun getDiffPreview(snap: FileRollbackSnapshot, allFilesAccessEnabled: Boolean): String {
        if (!snap.skippedReason.isNullOrBlank()) {
            return "Rollback unavailable for '${snap.path}': ${snap.skippedReason}"
        }
        val file = resolveTargetFile(snap.path, allFilesAccessEnabled).getOrNull()
            ?: return "Unable to resolve file path '${snap.path}'."
        val currentText = if (file.exists() && file.isFile) {
            runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        } else ""

        return if (!snap.existedBefore) {
            if (!file.exists()) {
                "No differences: '${snap.path}' is already absent (matches pre-edit state)."
            } else {
                UnifiedDiffGenerator.diff(snap.path, currentText, "")
                    .ifBlank { "Will delete newly created file '${snap.path}'." }
            }
        } else {
            val prev = readSnapshotContent(snap)
                ?: return "Snapshot backup content is missing for '${snap.path}'."
            UnifiedDiffGenerator.diff(snap.path, currentText, prev)
                .ifBlank { "No differences: '${snap.path}' already matches snapshot ${snap.id}." }
        }
    }

    fun markSnapshotsPreForkReadOnly(snapshots: List<FileRollbackSnapshot>): List<FileRollbackSnapshot> =
        snapshots.map { it.copy(preForkReadOnly = true) }

    fun restoreSnapshot(snap: FileRollbackSnapshot, allFilesAccessEnabled: Boolean): Result<String> = runCatching {
        if (snap.preForkReadOnly) {
            throw IllegalStateException("Cannot restore '${snap.path}': snapshot predates this conversation fork (protected).")
        }
        if (!snap.skippedReason.isNullOrBlank()) {
            throw IllegalStateException("Cannot restore '${snap.path}': ${snap.skippedReason}")
        }
        val file = resolveTargetFile(snap.path, allFilesAccessEnabled).getOrThrow()
        if (snap.existedBefore) {
            val prev = readSnapshotContent(snap)
                ?: throw IllegalStateException("Snapshot backup content is missing for '${snap.path}'.")
            file.parentFile?.mkdirs()
            file.writeText(prev, Charsets.UTF_8)
            "Restored '${snap.path}' from snapshot ${snap.id}."
        } else {
            if (file.exists()) {
                if (!file.delete()) throw IllegalStateException("Failed to delete '${snap.path}'.")
                "Removed '${snap.path}' (did not exist before snapshot ${snap.id})."
            } else {
                "'${snap.path}' is already absent (matches pre-edit snapshot ${snap.id})."
            }
        }
    }

    fun readSnapshotContent(snap: FileRollbackSnapshot): String? {
        if (snap.previousContent != null) return snap.previousContent
        val sp = snap.snapshotFilePath?.takeIf { it.isNotBlank() } ?: return null
        val bakFile = resolveSnapshotBackupFile(sp) ?: return null
        if (!bakFile.exists() || !bakFile.isFile) return null
        return runCatching { bakFile.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun resolveTargetFile(path: String, allFilesAccessEnabled: Boolean): Result<File> {
        val fm = fileAccessManager
        if (fm != null) return fm.resolveLocalFile(path, allFilesAccessEnabled)
        val ws = workspaceDir ?: return Result.failure(IllegalStateException("Workspace directory unavailable"))
        return runCatching {
            val wsCanon = ws.canonicalFile
            val candidate = if (File(path).isAbsolute) File(path).canonicalFile else File(wsCanon, path).canonicalFile
            if (candidate.path == wsCanon.path || candidate.path.startsWith(wsCanon.path + File.separator)) {
                candidate
            } else {
                throw SecurityException("Access denied for snapshot path '$path' outside workspace.")
            }
        }
    }

    private fun relativizeSnapshotFile(file: File, root: File?): String {
        pocketPaths?.toVirtualPath(file)?.let { return it }
        if (root == null) return file.absolutePath
        val rootCanon = runCatching { root.canonicalFile.path }.getOrDefault(root.absolutePath)
        val fileCanon = runCatching { file.canonicalFile.path }.getOrDefault(file.absolutePath)
        return if (fileCanon.startsWith(rootCanon + File.separator)) {
            fileCanon.removePrefix(rootCanon + File.separator).replace('\\', '/')
        } else {
            file.absolutePath
        }
    }

    private fun resolveSnapshotBackupFile(snapshotFilePath: String): File? {
        if (snapshotFilePath.startsWith(".pocket/") && pocketPaths != null) {
            return File(pocketPaths.rootDir, snapshotFilePath.removePrefix(".pocket/"))
        }
        val raw = File(snapshotFilePath)
        if (raw.isAbsolute) return raw
        val root = workspaceDir ?: fileAccessManager?.workspaceDir ?: return raw
        return File(root, snapshotFilePath)
    }
}
