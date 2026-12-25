package com.localagent.app.core.tools

import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val toolArgsJson = Json { ignoreUnknownKeys = true }

internal fun parseArgs(argumentsJson: String): Map<String, String> = runCatching {
    toolArgsJson.parseToJsonElement(argumentsJson).jsonObject.mapValues { (_, v) ->
        v.jsonPrimitive.contentOrNull ?: v.toString()
    }
}.getOrDefault(emptyMap())

/**
 * Lightweight line-based unified diff generator (`--- a/path`, `+++ b/path`, `@@ ... @@`)
 * used both in pre-approval HITL cards and post-edit inline diff cards.
 */
object UnifiedDiffGenerator {
    fun diff(path: String, before: String, after: String, contextLines: Int = 2, maxDiffLines: Int = 80): String {
        if (before == after) return ""
        val oldLines = if (before.isEmpty()) emptyList() else before.lines()
        val newLines = if (after.isEmpty()) emptyList() else after.lines()

        var prefix = 0
        while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }
        var oldEnd = oldLines.size
        var newEnd = newLines.size
        while (oldEnd > prefix && newEnd > prefix && oldLines[oldEnd - 1] == newLines[newEnd - 1]) {
            oldEnd--
            newEnd--
        }

        val ctxStart = (prefix - contextLines).coerceAtLeast(0)
        val oldCtxEnd = (oldEnd + contextLines).coerceAtMost(oldLines.size)
        val newCtxEnd = (newEnd + contextLines).coerceAtMost(newLines.size)

        val out = mutableListOf<String>()
        out.add("--- a/$path")
        out.add("+++ b/$path")
        out.add("@@ -${ctxStart + 1},${oldCtxEnd - ctxStart} +${ctxStart + 1},${newCtxEnd - ctxStart} @@")

        for (i in ctxStart until prefix) out.add(" ${oldLines[i]}")
        for (i in prefix until oldEnd) out.add("-${oldLines[i]}")
        for (i in prefix until newEnd) out.add("+${newLines[i]}")
        val tailCount = minOf(contextLines, oldLines.size - oldEnd, newLines.size - newEnd)
        for (i in 0 until tailCount) out.add(" ${oldLines[oldEnd + i]}")

        return if (out.size > maxDiffLines) {
            (out.take(maxDiffLines) + "... (+${out.size - maxDiffLines} more diff lines)").joinToString("\n")
        } else {
            out.joinToString("\n")
        }
    }
}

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
            name = "file_glob",
            description = "Find workspace files matching a glob pattern (e.g. '**/*.kt', '*.md', 'src/**/Main*').",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"pattern":{"type":"string"},"path":{"type":"string"}},"required":["pattern"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val pattern = args["pattern"].orEmpty().trim()
            val path = args["path"] ?: "."
            if (pattern.isBlank()) return ToolResult(false, "", "Missing required 'pattern'")

            val regex = globToRegex(pattern)
            return fileManager.resolveLocalFile(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { root ->
                    if (!root.exists()) return ToolResult(false, "", "Path not found: $path")
                    val hits = root.walkTopDown()
                        .maxDepth(8)
                        .filter { it.isFile }
                        .map { fileManager.relativizeIfWorkspace(it).replace('\\', '/') }
                        .filter { rel ->
                            val name = rel.substringAfterLast('/')
                            regex.matches(rel) || regex.matches(name)
                        }
                        .take(80)
                        .toList()
                    val out = if (hits.isEmpty()) "No files matched '$pattern'" else hits.joinToString("\n")
                    ToolResult(success = true, output = out, containsPrivateData = true)
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_read",
            description = "Read UTF-8 file contents with line numbers. Supports optional 1-indexed startLine and endLine ranges.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"},"startLine":{"type":"integer"},"endLine":{"type":"integer"}},"required":["path"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val path = args["path"].orEmpty()
            if (path.isBlank()) return ToolResult(false, "", "Missing required 'path' argument")
            val startLine = args["startLine"]?.toIntOrNull()?.coerceAtLeast(1)
            val endLine = args["endLine"]?.toIntOrNull()?.coerceAtLeast(1)

            return fileManager.readTextFromSafOrLocal(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { content ->
                    val lines = content.lines()
                    val total = lines.size
                    val from = (startLine ?: 1).coerceIn(1, total.coerceAtLeast(1))
                    val defaultEnd = if (startLine != null && endLine == null) (from + 199) else (endLine ?: minOf(total, 250))
                    val to = defaultEnd.coerceIn(from, total.coerceAtLeast(1))

                    val numbered = buildString {
                        appendLine("File: $path (showing lines $from-$to of $total)")
                        if (content.isNotEmpty()) {
                            for (ln in from..to) {
                                appendLine("$ln: ${lines[ln - 1]}")
                            }
                        }
                        if (to < total) {
                            append("...[${total - to} more lines; call file_read(path=\"$path\", startLine=${to + 1}, endLine=${minOf(total, to + 200)})]")
                        }
                    }.trimEnd()
                    ToolResult(success = true, output = numbered, untrustedContent = true, containsPrivateData = true)
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_write",
            description = "Create or overwrite a text file inside an authorized folder and return a unified diff.",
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
                    val before = if (file.exists() && file.isFile) runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("") else ""
                    file.parentFile?.mkdirs()
                    file.writeText(content, Charsets.UTF_8)
                    val rel = fileManager.relativizeIfWorkspace(file)
                    val diff = UnifiedDiffGenerator.diff(rel, before, content)
                    ToolResult(
                        success = true,
                        output = "Wrote ${content.toByteArray().size} bytes to $rel",
                        diffPreview = diff.takeIf { it.isNotBlank() }
                    )
                },
                onFailure = { ToolResult(false, "", it.message) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_edit",
            description = "Surgically replace exact target text inside an existing file and return a unified diff. Set replaceAll=true if target occurs multiple times.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.WRITE_LOCAL,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"},"target":{"type":"string"},"replacement":{"type":"string"},"replaceAll":{"type":"boolean"}},"required":["path","target","replacement"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val path = args["path"].orEmpty()
            val target = args["target"].orEmpty()
            val replacement = args["replacement"] ?: ""
            val replaceAll = args["replaceAll"]?.toBooleanStrictOrNull() == true
            if (path.isBlank() || target.isEmpty()) return ToolResult(false, "", "Missing 'path' or 'target'")
            return fileManager.resolveLocalFile(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { file ->
                    if (!file.exists()) return ToolResult(false, "", "File not found: $path")
                    val orig = file.readText(Charsets.UTF_8)
                    if (!orig.contains(target)) {
                        return ToolResult(
                            success = false,
                            output = "",
                            errorMessage = "Target text not found in $path",
                            diagnosticHint = "Call file_read(path=\"$path\") to verify exact text and whitespace before retrying file_edit."
                        )
                    }
                    val occurrences = countOccurrences(orig, target)
                    if (occurrences > 1 && !replaceAll) {
                        return ToolResult(
                            success = false,
                            output = "",
                            errorMessage = "Target text matched multiple ($occurrences) locations in $path",
                            diagnosticHint = "Include 2-3 surrounding lines in 'target' to make it unique, or set replaceAll=true."
                        )
                    }
                    val updated = if (replaceAll) orig.replace(target, replacement) else orig.replaceFirst(target, replacement)
                    file.writeText(updated, Charsets.UTF_8)
                    val rel = fileManager.relativizeIfWorkspace(file)
                    val diff = UnifiedDiffGenerator.diff(rel, orig, updated)
                    ToolResult(
                        success = true,
                        output = "Updated $rel ($occurrences replacement${if (occurrences == 1) "" else "s"}):\n$diff",
                        diffPreview = diff.takeIf { it.isNotBlank() }
                    )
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

private fun countOccurrences(haystack: String, needle: String): Int {
    if (needle.isEmpty()) return 0
    var count = 0
    var idx = 0
    while (true) {
        val found = haystack.indexOf(needle, idx)
        if (found < 0) break
        count++
        idx = found + needle.length
    }
    return count
}

private fun globToRegex(glob: String): Regex {
    val sb = StringBuilder("^")
    var i = 0
    while (i < glob.length) {
        val c = glob[i]
        when {
            c == '*' && i + 1 < glob.length && glob[i + 1] == '*' -> {
                if (i + 2 < glob.length && glob[i + 2] == '/') {
                    sb.append("(?:.*/)?")
                    i += 3
                } else {
                    sb.append(".*")
                    i += 2
                }
            }
            c == '*' -> { sb.append("[^/]*"); i++ }
            c == '?' -> { sb.append("[^/]"); i++ }
            c in ".()+-^$|[]\\{}" -> { sb.append('\\').append(c); i++ }
            else -> { sb.append(c); i++ }
        }
    }
    sb.append('$')
    return Regex(sb.toString(), RegexOption.IGNORE_CASE)
}
