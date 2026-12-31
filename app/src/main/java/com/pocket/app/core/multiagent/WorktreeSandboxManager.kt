package com.pocket.app.core.multiagent

import com.pocket.app.core.model.SubagentWorktreeRecord
import com.pocket.app.core.skills.UnifiedRulesAndMemoryEngine
import com.pocket.app.core.storage.PocketPaths
import com.pocket.app.core.tools.UnifiedDiffGenerator
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
private data class WorktreeBaselineManifest(
    val worktreeId: String,
    val subagentName: String,
    val childThreadId: String,
    val mode: String,
    val baselineFiles: Map<String, String> = emptyMap() // relPath -> initial UTF-8 content
)

/**
 * v1.4.14 Pillar 5 — Claude Code `--worktree` & Antigravity `workspace: "branch" | "share"` Sandbox Manager:
 * Creates isolated working copies under `.pocket/sandbox/worktrees/<worktreeId>/` so parallel
 * subagents and `/swarm` authors can edit files without colliding, while sharing Auto-Memory and
 * offering 1-tap Unified Diff inspection, Merge, or Discard in the Auxiliary Review Pane.
 */
class WorktreeSandboxManager(
    private val parentWorkspaceDir: File,
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(parentWorkspaceDir)
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    val worktreesRootDir: File = pocketPaths.worktreesDir.apply { mkdirs() }

    companion object {
        private const val MAX_SINGLE_FILE_BYTES = 1_500_000L
        private const val MAX_TOTAL_COPY_BYTES = 12_000_000L
        private val SKIPPED_TOP_DIRS = setOf(".git", ".gradle", ".kotlin", ".pocket", "build", "node_modules", "releases")
    }

    fun createWorktree(
        subagentName: String,
        childThreadId: String,
        mode: String = "branch"
    ): Pair<File, SubagentWorktreeRecord> {
        val cleanSlug = subagentName.lowercase().replace(Regex("[^a-z0-9_-]"), "-").take(20).ifBlank { "worker" }
        val wtId = "${cleanSlug}-${UUID.randomUUID().toString().take(6)}"
        val wtDir = File(worktreesRootDir, wtId).apply { mkdirs() }

        val baselines = LinkedHashMap<String, String>()
        var copiedBytes = 0L
        val parentCanon = parentWorkspaceDir.canonicalFile

        parentWorkspaceDir.walkTopDown()
            .onEnter { dir ->
                if (dir == parentWorkspaceDir) true
                else {
                    val rel = dir.canonicalFile.relativeTo(parentCanon).path.replace('\\', '/')
                    val top = rel.substringBefore('/')
                    top !in SKIPPED_TOP_DIRS &&
                        !rel.startsWith(".harness/worktrees") &&
                        !rel.startsWith(".harness/snapshots") &&
                        !rel.startsWith(".harness/scratch")
                }
            }
            .filter { it.isFile }
            .forEach { src ->
                val rel = src.canonicalFile.relativeTo(parentCanon).path.replace('\\', '/')
                if (UnifiedRulesAndMemoryEngine.isSensitiveRuleTarget(rel)) return@forEach
                if (src.length() > MAX_SINGLE_FILE_BYTES || copiedBytes + src.length() > MAX_TOTAL_COPY_BYTES) return@forEach
                val dst = File(wtDir, rel)
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
                copiedBytes += src.length()
                if (!rel.startsWith(".harness/")) {
                    runCatching { src.readText(Charsets.UTF_8) }.getOrNull()?.let { txt ->
                        baselines[rel] = txt
                    }
                }
            }

        val manifest = WorktreeBaselineManifest(
            worktreeId = wtId,
            subagentName = subagentName,
            childThreadId = childThreadId,
            mode = mode,
            baselineFiles = baselines
        )
        File(wtDir, ".harness").mkdirs()
        File(wtDir, ".harness/_worktree_baseline.json").writeText(
            json.encodeToString(manifest) + "\n",
            Charsets.UTF_8
        )

        val record = SubagentWorktreeRecord(
            worktreeId = wtId,
            subagentName = subagentName,
            childThreadId = childThreadId,
            mode = mode,
            relativeDir = pocketPaths.toVirtualPath(wtDir) ?: ".pocket/sandbox/worktrees/$wtId",
            modifiedFiles = emptyList(),
            status = "ACTIVE"
        )
        return wtDir to record
    }

    fun inspectChanges(worktreeId: String): Pair<List<String>, String> {
        val wtDir = resolveWorktreeDir(worktreeId) ?: return emptyList<String>() to "Worktree '$worktreeId' not found."
        val manifestFile = File(wtDir, ".harness/_worktree_baseline.json")
        if (!manifestFile.exists()) return emptyList<String>() to "Worktree baseline missing."
        val manifest = runCatching {
            json.decodeFromString<WorktreeBaselineManifest>(manifestFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return emptyList<String>() to "Invalid worktree baseline."

        val currentFiles = collectUserFiles(wtDir)
        val allPaths = (manifest.baselineFiles.keys + currentFiles.keys).toSortedSet()
        val modifiedPaths = mutableListOf<String>()
        val diffChunks = mutableListOf<String>()

        for (rel in allPaths) {
            val before = manifest.baselineFiles[rel]
            val after = currentFiles[rel]
            if (before != after) {
                modifiedPaths.add(rel)
                val d = UnifiedDiffGenerator.diff(rel, before.orEmpty(), after.orEmpty())
                if (d.isNotBlank()) diffChunks.add(d)
            }
        }
        val combinedDiff = if (diffChunks.isEmpty()) "(No file modifications in worktree '$worktreeId'.)"
        else diffChunks.joinToString("\n\n")
        return modifiedPaths to combinedDiff
    }

    fun finalizeRecord(record: SubagentWorktreeRecord, summary: String = ""): SubagentWorktreeRecord {
        val (modified, _) = inspectChanges(record.worktreeId)
        return record.copy(
            modifiedFiles = modified,
            status = if (modified.isNotEmpty()) "READY_TO_MERGE" else "CLEAN",
            summary = summary.take(240),
            updatedAtMs = System.currentTimeMillis()
        )
    }

    /**
     * Merges modified/added/deleted files from [worktreeId] into [parentWorkspaceDir]
     * and returns the list of merged relative file paths.
     */
    fun mergeIntoParent(worktreeId: String): Result<List<String>> = runCatching {
        val wtDir = resolveWorktreeDir(worktreeId) ?: error("Worktree '$worktreeId' not found")
        val manifestFile = File(wtDir, ".harness/_worktree_baseline.json")
        val manifest = json.decodeFromString<WorktreeBaselineManifest>(manifestFile.readText(Charsets.UTF_8))
        val currentFiles = collectUserFiles(wtDir)
        val allPaths = (manifest.baselineFiles.keys + currentFiles.keys).toSortedSet()
        val merged = mutableListOf<String>()
        val parentCanon = parentWorkspaceDir.canonicalFile

        for (rel in allPaths) {
            if (UnifiedRulesAndMemoryEngine.isSensitiveRuleTarget(rel)) continue
            val before = manifest.baselineFiles[rel]
            val after = currentFiles[rel]
            if (before == after) continue
            val dst = File(parentCanon, rel).canonicalFile
            if (!dst.path.startsWith(parentCanon.path)) continue
            if (after == null) {
                if (dst.exists() && dst.isFile) {
                    dst.delete()
                    merged.add(rel)
                }
            } else {
                dst.parentFile?.mkdirs()
                dst.writeText(after, Charsets.UTF_8)
                merged.add(rel)
            }
        }
        merged
    }

    fun discardWorktree(worktreeId: String): Boolean {
        val wtDir = resolveWorktreeDir(worktreeId) ?: return false
        return runCatching { wtDir.deleteRecursively() }.getOrDefault(false)
    }

    private fun resolveWorktreeDir(worktreeId: String): File? {
        val clean = worktreeId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "")
        if (clean.isEmpty()) return null
        val dir = File(worktreesRootDir, clean).canonicalFile
        val rootCanon = worktreesRootDir.canonicalFile
        return if (dir.exists() && dir.isDirectory && dir.path.startsWith(rootCanon.path + File.separator)) dir else null
    }

    private fun collectUserFiles(wtDir: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val wtCanon = wtDir.canonicalFile
        wtDir.walkTopDown()
            .onEnter { dir ->
                if (dir == wtDir) true
                else {
                    val rel = dir.canonicalFile.relativeTo(wtCanon).path.replace('\\', '/')
                    val top = rel.substringBefore('/')
                    top !in SKIPPED_TOP_DIRS && !rel.startsWith(".harness")
                }
            }
            .filter { it.isFile && it.length() <= MAX_SINGLE_FILE_BYTES }
            .forEach { f ->
                val rel = f.canonicalFile.relativeTo(wtCanon).path.replace('\\', '/')
                if (!UnifiedRulesAndMemoryEngine.isSensitiveRuleTarget(rel)) {
                    runCatching { f.readText(Charsets.UTF_8) }.getOrNull()?.let { out[rel] = it }
                }
            }
        return out
    }
}
