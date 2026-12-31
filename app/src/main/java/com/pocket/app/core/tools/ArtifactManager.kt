package com.pocket.app.core.tools

import com.pocket.app.core.model.AgentArtifactRecord
import com.pocket.app.core.model.ToolCategory
import com.pocket.app.core.model.ToolRiskLevel
import com.pocket.app.core.storage.PocketPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

@Serializable
private data class PersistedArtifactManifest(
    val artifacts: List<AgentArtifactRecord> = emptyList()
)

/**
 * v1.4.14 Pillar 4 — Antigravity Persistent Artifacts Engine:
 * Stores structured Markdown, Mermaid, HTML widget, and implementation-plan deliverables
 * directly inside `.pocket/pocket/brain/<safeThreadId>/` (mirroring `.gemini/antigravity/brain/<conv-id>/`)
 * with `Summary`, `UserFacing`, and `RequestFeedback` (1-tap Proceed / Request Changes).
 */
class ArtifactManager(
    private val workspaceDir: File,
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    val rootArtifactsDir: File = pocketPaths.brainRootDir.apply { mkdirs() }

    private fun safeThreadSlug(threadId: String): String =
        PocketPaths.safeSlug(threadId, fallback = "default", maxLen = 48)

    private fun threadDir(threadId: String): File =
        File(rootArtifactsDir, safeThreadSlug(threadId)).apply { mkdirs() }

    private fun manifestFile(threadId: String): File =
        File(threadDir(threadId), "_manifest.json")

    @Synchronized
    fun listArtifacts(threadId: String): List<AgentArtifactRecord> {
        val mf = manifestFile(threadId)
        if (!mf.exists() || !mf.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<PersistedArtifactManifest>(mf.readText(Charsets.UTF_8)).artifacts
                .sortedByDescending { it.updatedAtMs }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun writeArtifact(
        threadId: String,
        fileName: String,
        content: String,
        title: String = "",
        summary: String = "",
        userFacing: Boolean = true,
        requestFeedback: Boolean = false
    ): Result<AgentArtifactRecord> = runCatching {
        val cleanName = fileName.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .take(64)
            .let {
                when {
                    it.isBlank() -> "artifact_${System.currentTimeMillis()}.md"
                    !it.contains('.') -> "$it.md"
                    else -> it
                }
            }
        require(!cleanName.startsWith("_manifest")) { "Reserved artifact filename" }

        val dir = threadDir(threadId)
        val target = File(dir, cleanName)
        val brainCanon = rootArtifactsDir.canonicalFile
        val targetCanon = target.canonicalFile
        require(targetCanon.path.startsWith(brainCanon.path)) { "Artifact path outside brain directory" }
        targetCanon.writeText(content, Charsets.UTF_8)

        val relPath = pocketPaths.toVirtualPath(targetCanon)
            ?: targetCanon.relativeTo(brainCanon).path.replace('\\', '/')
        val existing = listArtifacts(threadId)
        val prev = existing.firstOrNull { it.fileName.equals(cleanName, ignoreCase = true) }
        val inferredTitle = title.trim().ifBlank {
            content.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("# ") }
                ?.removePrefix("# ")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: cleanName.substringBeforeLast('.')
        }
        val inferredSummary = summary.trim().ifBlank {
            content.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("```") }
                ?.take(160)
                ?: "Structured deliverable ($cleanName)"
        }

        val record = AgentArtifactRecord(
            id = prev?.id ?: "art-${UUID.randomUUID().toString().take(8)}",
            threadId = threadId,
            fileName = cleanName,
            relativePath = relPath,
            title = inferredTitle,
            summary = inferredSummary,
            userFacing = userFacing,
            requestFeedback = requestFeedback,
            feedbackResolved = false,
            updatedAtMs = System.currentTimeMillis()
        )
        val updatedList = listOf(record) + existing.filterNot { it.id == record.id }
        manifestFile(threadId).writeText(
            json.encodeToString(PersistedArtifactManifest(updatedList)) + "\n",
            Charsets.UTF_8
        )
        record
    }

    fun readArtifactContent(record: AgentArtifactRecord): String {
        val candidate = when {
            record.relativePath.startsWith(".pocket/") ->
                File(pocketPaths.rootDir, record.relativePath.removePrefix(".pocket/"))
            File(record.relativePath).isAbsolute -> File(record.relativePath)
            else -> {
                val inBrain = File(threadDir(record.threadId), record.fileName)
                if (inBrain.exists() && inBrain.isFile) inBrain else File(workspaceDir, record.relativePath)
            }
        }
        if (!candidate.exists() || !candidate.isFile) return "(Artifact file '${record.relativePath}' not found.)"
        return runCatching { candidate.readText(Charsets.UTF_8) }.getOrDefault("")
    }

    @Synchronized
    fun markFeedbackResolved(threadId: String, artifactId: String): AgentArtifactRecord? {
        val cur = listArtifacts(threadId)
        var resolved: AgentArtifactRecord? = null
        val next = cur.map { rec ->
            if (rec.id == artifactId) {
                rec.copy(feedbackResolved = true, updatedAtMs = System.currentTimeMillis()).also { resolved = it }
            } else rec
        }
        if (resolved != null) {
            manifestFile(threadId).writeText(
                json.encodeToString(PersistedArtifactManifest(next)) + "\n",
                Charsets.UTF_8
            )
        }
        return resolved
    }
}

fun createArtifactTools(
    artifactManager: ArtifactManager,
    onArtifactSaved: (String, AgentArtifactRecord) -> Unit = { _, _ -> }
): List<AgentTool> {
    val json = Json { ignoreUnknownKeys = true }
    return listOf(
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "write_artifact",
                description = "Create or update a structured Antigravity Markdown/HTML/Mermaid artifact in .harness/artifacts/<thread>/ for user review in the Auxiliary Pane, with optional Proceed feedback gate.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"fileName":{"type":"string","description":"Artifact filename, e.g. 'implementation_plan.md' or 'architecture.md'"},"title":{"type":"string","description":"Human-readable artifact title"},"summary":{"type":"string","description":"Concise summary of the artifact's contents and purpose"},"content":{"type":"string","description":"Full Markdown (supports [!NOTE] alerts, mermaid, carousel, LaTeX math) or HTML content"},"userFacing":{"type":"boolean","description":"Present in Auxiliary Review Pane (default true)"},"requestFeedback":{"type":"boolean","description":"Show Proceed / Request Changes feedback buttons to the user (default false)"}},"required":["fileName","content"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                    ?: return ToolResult(false, "", "Invalid JSON arguments for write_artifact")
                val fileName = obj["fileName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val content = obj["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (fileName.isBlank() || content.isBlank()) {
                    return ToolResult(false, "", "Both 'fileName' and 'content' are required for write_artifact")
                }
                val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val summary = obj["summary"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val userFacing = obj["userFacing"]?.jsonPrimitive?.booleanOrNull ?: true
                val requestFeedback = obj["requestFeedback"]?.jsonPrimitive?.booleanOrNull ?: false

                return artifactManager.writeArtifact(
                    threadId = context.threadId,
                    fileName = fileName,
                    content = content,
                    title = title,
                    summary = summary,
                    userFacing = userFacing,
                    requestFeedback = requestFeedback
                ).fold(
                    onSuccess = { rec ->
                        onArtifactSaved(context.threadId, rec)
                        val feedbackNote = if (rec.requestFeedback) " [Awaiting user Proceed feedback in Auxiliary Pane]" else ""
                        ToolResult(
                            success = true,
                            output = "Saved artifact '${rec.title}' (`${rec.relativePath}`).$feedbackNote\nSummary: ${rec.summary}"
                        )
                    },
                    onFailure = { err ->
                        ToolResult(false, "", err.message ?: "Failed to save artifact")
                    }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "read_artifact",
                description = "Read an existing artifact from the current conversation's .harness/artifacts/ library.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"fileName":{"type":"string","description":"Artifact fileName or id to read (omit to list all artifacts)"}},"required":[]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val target = args["fileName"].orEmpty().trim()
                val all = artifactManager.listArtifacts(context.threadId)
                if (all.isEmpty()) return ToolResult(true, "No artifacts saved in this conversation yet.")
                if (target.isBlank()) {
                    val listing = all.joinToString("\n") { "- `${it.fileName}` (${it.title}): ${it.summary}" }
                    return ToolResult(true, "Saved Artifacts (${all.size}):\n$listing")
                }
                val found = all.firstOrNull {
                    it.fileName.equals(target, ignoreCase = true) || it.id.equals(target, ignoreCase = true)
                } ?: return ToolResult(false, "", "Artifact '$target' not found.")
                return ToolResult(true, artifactManager.readArtifactContent(found))
            }
        }
    )
}
