package com.localagent.app.core.tools

import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

private val toolArgsJson = Json { ignoreUnknownKeys = true }

internal fun parseArgs(argumentsJson: String): Map<String, String> = runCatching {
    toolArgsJson.parseToJsonElement(argumentsJson).jsonObject.mapValues { (_, v) ->
        v.jsonPrimitive.contentOrNull ?: v.toString()
    }
}.getOrDefault(emptyMap())

fun createFileTools(fileManager: FileAccessManager): List<AgentTool> = listOf(
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_list",
            description = "List files and directories inside the authorized workspace, SAF folders, or internal storage (if enabled).",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string","description":"Relative workspace path or absolute path if permitted"}}}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val path = parseArgs(argumentsJson)["path"] ?: "."
            return fileManager.listEntries(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { entries ->
                    val text = if (entries.isEmpty()) "(empty directory)" else entries.joinToString("\n") {
                        val kind = if (it.isDirectory) "[DIR]" else "[FILE ${it.sizeBytes}B]"
                        "$kind ${it.path} (${it.source})"
                    }
                    ToolResult(success = true, output = text, containsPrivateData = true)
                },
                onFailure = { ToolResult(success = false, output = "", errorMessage = it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_read",
            description = "Read UTF-8 contents of a file within authorized workspace, SAF URI, or allowed storage.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val path = parseArgs(argumentsJson)["path"].orEmpty()
            if (path.isBlank()) return ToolResult(false, "", "Missing required 'path' argument")
            return fileManager.readTextFromSafOrLocal(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { content ->
                    val trimmed = if (content.length > 16_000) content.take(16_000) + "\n...[truncated]" else content
                    ToolResult(success = true, output = trimmed, untrustedContent = true, containsPrivateData = true)
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_write",
            description = "Create or overwrite a text file inside an authorized folder.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.WRITE_LOCAL,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val path = args["path"].orEmpty()
            val content = args["content"] ?: ""
            if (path.isBlank()) return ToolResult(false, "", "Missing required 'path' argument")
            return fileManager.resolveLocalFile(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { file ->
                    file.parentFile?.mkdirs()
                    file.writeText(content, Charsets.UTF_8)
                    ToolResult(true, "Wrote ${content.toByteArray().size} bytes to ${fileManager.relativizeIfWorkspace(file)}")
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_edit",
            description = "Replace target text inside an existing file.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.WRITE_LOCAL,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"},"target":{"type":"string"},"replacement":{"type":"string"}},"required":["path","target","replacement"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val path = args["path"].orEmpty()
            val target = args["target"].orEmpty()
            val replacement = args["replacement"] ?: ""
            if (path.isBlank() || target.isEmpty()) return ToolResult(false, "", "Missing 'path' or 'target'")
            return fileManager.resolveLocalFile(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { file ->
                    if (!file.exists()) return ToolResult(false, "", "File not found: $path")
                    val orig = file.readText(Charsets.UTF_8)
                    if (!orig.contains(target)) return ToolResult(false, "", "Target text not found in $path")
                    file.writeText(orig.replace(target, replacement), Charsets.UTF_8)
                    ToolResult(true, "Updated ${fileManager.relativizeIfWorkspace(file)}")
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_search",
            description = "Search for text across files in the authorized workspace directory.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"},"path":{"type":"string"}},"required":["query"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val query = args["query"].orEmpty()
            val path = args["path"] ?: "."
            if (query.isBlank()) return ToolResult(false, "", "Missing 'query'")
            return fileManager.resolveLocalFile(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { root ->
                    val matches = mutableListOf<String>()
                    root.walkTopDown().maxDepth(5).filter { it.isFile && it.length() < 512_000 }.forEach { f ->
                        val rel = fileManager.relativizeIfWorkspace(f)
                        runCatching {
                            f.readLines().forEachIndexed { idx, line ->
                                if (line.contains(query, ignoreCase = true) && matches.size < 40) {
                                    matches.add("$rel:${idx + 1}: ${line.trim().take(160)}")
                                }
                            }
                        }
                    }
                    ToolResult(
                        success = true,
                        output = if (matches.isEmpty()) "No matches for '$query'" else matches.joinToString("\n"),
                        untrustedContent = matches.isNotEmpty(),
                        containsPrivateData = true
                    )
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_delete",
            description = "Delete a file inside an authorized folder.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.DESTRUCTIVE,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val path = parseArgs(argumentsJson)["path"].orEmpty()
            if (path.isBlank()) return ToolResult(false, "", "Missing 'path'")
            return fileManager.resolveLocalFile(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { file ->
                    if (!file.exists()) return ToolResult(false, "", "File not found: $path")
                    if (file.canonicalFile == fileManager.workspaceDir.canonicalFile) {
                        return ToolResult(false, "", "Refusing to delete workspace root directory")
                    }
                    val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
                    if (ok) ToolResult(true, "Deleted $path") else ToolResult(false, "", "Failed to delete $path")
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    }
)
