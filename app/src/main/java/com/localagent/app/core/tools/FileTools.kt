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
 * True LCS multi-hunk unified diff generator (`--- a/path`, `+++ b/path`, `@@ ... @@`)
 * used both in pre-approval HITL cards and post-edit inline diff cards.
 * Distant edits produce separate `@@` hunks instead of marking intervening unchanged lines.
 */
object UnifiedDiffGenerator {
    private enum class OpKind { EQUAL, DELETE, INSERT }
    private data class DiffOp(val kind: OpKind, val oldIndex: Int, val newIndex: Int, val text: String)

    fun diff(path: String, before: String, after: String, contextLines: Int = 2, maxDiffLines: Int = 120): String {
        if (before == after) return ""
        val oldLines = if (before.isEmpty()) emptyList() else before.lines()
        val newLines = if (after.isEmpty()) emptyList() else after.lines()
        val ctx = contextLines.coerceAtLeast(0)

        // Trim common prefix & suffix first so large files with localized edits stay O(changed^2)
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

        val midOld = oldLines.subList(prefix, oldEnd)
        val midNew = newLines.subList(prefix, newEnd)

        val ops = mutableListOf<DiffOp>()
        for (i in 0 until prefix) {
            ops.add(DiffOp(OpKind.EQUAL, i, i, oldLines[i]))
        }

        val cellCount = midOld.size.toLong() * midNew.size.toLong()
        if (cellCount <= 2_500_000L && midOld.isNotEmpty() && midNew.isNotEmpty()) {
            // Standard DP LCS on the changed middle region
            val m = midOld.size
            val n = midNew.size
            val dp = Array(m + 1) { IntArray(n + 1) }
            for (i in m - 1 downTo 0) {
                val a = midOld[i]
                val row = dp[i]
                val nextRow = dp[i + 1]
                for (j in n - 1 downTo 0) {
                    row[j] = if (a == midNew[j]) nextRow[j + 1] + 1
                    else maxOf(nextRow[j], row[j + 1])
                }
            }
            var i = 0
            var j = 0
            while (i < m && j < n) {
                when {
                    midOld[i] == midNew[j] -> {
                        ops.add(DiffOp(OpKind.EQUAL, prefix + i, prefix + j, midOld[i]))
                        i++
                        j++
                    }
                    dp[i + 1][j] >= dp[i][j + 1] -> {
                        ops.add(DiffOp(OpKind.DELETE, prefix + i, prefix + j, midOld[i]))
                        i++
                    }
                    else -> {
                        ops.add(DiffOp(OpKind.INSERT, prefix + i, prefix + j, midNew[j]))
                        j++
                    }
                }
            }
            while (i < m) {
                ops.add(DiffOp(OpKind.DELETE, prefix + i, prefix + j, midOld[i]))
                i++
            }
            while (j < n) {
                ops.add(DiffOp(OpKind.INSERT, prefix + i, prefix + j, midNew[j]))
                j++
            }
        } else {
            for (i in midOld.indices) {
                ops.add(DiffOp(OpKind.DELETE, prefix + i, prefix, midOld[i]))
            }
            for (j in midNew.indices) {
                ops.add(DiffOp(OpKind.INSERT, oldEnd, prefix + j, midNew[j]))
            }
        }

        val suffixLen = oldLines.size - oldEnd
        for (k in 0 until suffixLen) {
            ops.add(DiffOp(OpKind.EQUAL, oldEnd + k, newEnd + k, oldLines[oldEnd + k]))
        }

        // Group non-EQUAL ops into hunks separated by > 2 * contextLines EQUAL lines
        val changedIndices = ops.indices.filter { ops[it].kind != OpKind.EQUAL }
        if (changedIndices.isEmpty()) return ""

        val hunkRanges = mutableListOf<IntRange>()
        var hunkStart = (changedIndices.first() - ctx).coerceAtLeast(0)
        var hunkEnd = (changedIndices.first() + ctx).coerceAtMost(ops.lastIndex)
        for (idx in changedIndices.drop(1)) {
            val nextStart = (idx - ctx).coerceAtLeast(0)
            val nextEnd = (idx + ctx).coerceAtMost(ops.lastIndex)
            if (nextStart <= hunkEnd + 1) {
                hunkEnd = maxOf(hunkEnd, nextEnd)
            } else {
                hunkRanges.add(hunkStart..hunkEnd)
                hunkStart = nextStart
                hunkEnd = nextEnd
            }
        }
        hunkRanges.add(hunkStart..hunkEnd)

        val out = mutableListOf<String>()
        out.add("--- a/$path")
        out.add("+++ b/$path")
        for (range in hunkRanges) {
            val slice = ops.subList(range.first, range.last + 1)
            val oldStart = (slice.firstOrNull()?.oldIndex ?: 0) + 1
            val newStart = (slice.firstOrNull()?.newIndex ?: 0) + 1
            val oldCount = slice.count { it.kind != OpKind.INSERT }
            val newCount = slice.count { it.kind != OpKind.DELETE }
            out.add("@@ -$oldStart,$oldCount +$newStart,$newCount @@")
            for (op in slice) {
                when (op.kind) {
                    OpKind.EQUAL -> out.add(" ${op.text}")
                    OpKind.DELETE -> out.add("-${op.text}")
                    OpKind.INSERT -> out.add("+${op.text}")
                }
            }
        }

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
            description = "List files and directories inside the authorized workspace, SAF folders (`saf://...`), or internal storage (if enabled).",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string","description":"Relative workspace path, saf:// virtual path, or absolute path if permitted"}}}"""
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
                onFailure = { buildFileToolError(path, it) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_glob",
            description = "Find workspace or SAF (`saf://...`) files matching a glob pattern (e.g. '**/*.kt', '*.md', 'src/**/Main*').",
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
            return fileManager.globFiles(path, regex, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { hits ->
                    val out = if (hits.isEmpty()) "No files matched '$pattern'" else hits.joinToString("\n")
                    ToolResult(success = true, output = out, containsPrivateData = true)
                },
                onFailure = { buildFileToolError(path, it) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_read",
            description = "Read UTF-8 file contents (workspace, SAF `saf://...`, or storage) with line numbers and a 2 MB safety cap. Supports optional 1-indexed startLine and endLine ranges.",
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
                onFailure = { buildFileToolError(path, it) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_write",
            description = "Create or overwrite a text file inside an authorized workspace or SAF (`saf://...`) folder and return a unified diff.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.WRITE_LOCAL,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"}},"required":["path","content"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val path = args["path"].orEmpty()
            val content = args["content"] ?: ""
            if (path.isBlank()) return ToolResult(false, "", "Missing required 'path' argument")
            return fileManager.writeText(path, content, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { res ->
                    val diff = UnifiedDiffGenerator.diff(res.displayPath, res.previousContent, content)
                    ToolResult(
                        success = true,
                        output = "Wrote ${res.bytesWritten} bytes to ${res.displayPath}",
                        diffPreview = diff.takeIf { it.isNotBlank() }
                    )
                },
                onFailure = { buildFileToolError(path, it) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_edit",
            description = "Surgically replace exact target text inside an existing workspace or SAF (`saf://...`) file and return a unified diff. Set replaceAll=true if target occurs multiple times.",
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

            val orig = fileManager.readTextFromSafOrLocal(path, context.policy.allFilesAccessEnabled).getOrElse { err ->
                return buildFileToolError(path, err)
            }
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
            return fileManager.writeText(path, updated, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { res ->
                    val diff = UnifiedDiffGenerator.diff(res.displayPath, orig, updated)
                    ToolResult(
                        success = true,
                        output = "Updated ${res.displayPath} ($occurrences replacement${if (occurrences == 1) "" else "s"}):\n$diff",
                        diffPreview = diff.takeIf { it.isNotBlank() }
                    )
                },
                onFailure = { buildFileToolError(path, it) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_search",
            description = "Search for literal text or regex across files in the workspace or SAF (`saf://...`). Supports optional glob file filtering, .gitignore/binary skipping, maxDepth, maxHits, and surrounding contextLines.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"},"path":{"type":"string"},"isRegex":{"type":"boolean"},"glob":{"type":"string","description":"Optional glob filter e.g. '*.kt' or '**/*.md'"},"maxDepth":{"type":"integer"},"maxHits":{"type":"integer"},"contextLines":{"type":"integer"}},"required":["query"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val query = args["query"].orEmpty()
            val path = args["path"] ?: "."
            val isRegex = args["isRegex"]?.toBooleanStrictOrNull() == true
            val glob = args["glob"]?.takeIf { it.isNotBlank() }
            val maxDepth = args["maxDepth"]?.toIntOrNull()?.coerceIn(1, 16) ?: 6
            val maxHits = args["maxHits"]?.toIntOrNull()?.coerceIn(1, 120) ?: 40
            val contextLines = args["contextLines"]?.toIntOrNull()?.coerceIn(0, 5) ?: 0
            if (query.isBlank()) return ToolResult(false, "", "Missing 'query'")
            return fileManager.searchFiles(
                path = path,
                query = query,
                allFilesEnabled = context.policy.allFilesAccessEnabled,
                maxDepth = maxDepth,
                maxMatches = maxHits,
                isRegex = isRegex,
                glob = glob,
                contextLines = contextLines
            ).fold(
                onSuccess = { matches ->
                    ToolResult(
                        success = true,
                        output = if (matches.isEmpty()) "No matches for '$query'" else matches.joinToString("\n"),
                        untrustedContent = matches.isNotEmpty(),
                        containsPrivateData = true
                    )
                },
                onFailure = { buildFileToolError(path, it) }
            )
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "file_delete",
            description = "Delete a file or folder inside an authorized workspace or SAF (`saf://...`) folder.",
            category = ToolCategory.FILES,
            riskLevel = ToolRiskLevel.DESTRUCTIVE,
            parametersSchemaJson = """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val path = parseArgs(argumentsJson)["path"].orEmpty()
            if (path.isBlank()) return ToolResult(false, "", "Missing 'path'")
            return fileManager.deletePath(path, context.policy.allFilesAccessEnabled).fold(
                onSuccess = { msg -> ToolResult(true, msg) },
                onFailure = { err -> buildFileToolError(path, err) }
            )
        }
    }
)

private fun buildFileToolError(path: String, err: Throwable): ToolResult {
    val msg = err.message ?: err::class.java.simpleName
    val lower = msg.lowercase()
    val isAccessDenied = err is SecurityException ||
        lower.contains("access denied") ||
        lower.contains("outside authorized workspace") ||
        lower.contains("not authorized")
    val hint = if (isAccessDenied) {
        val trimmed = path.trim()
        val leadingSlashTip = if (trimmed.startsWith("/") && !trimmed.startsWith("//")) {
            val rel = trimmed.trimStart('/')
            "If '$rel' is inside the authorized workspace, use the relative path '$rel' (without a leading '/'). "
        } else ""
        leadingSlashTip +
            "Do NOT bypass sandbox restrictions (e.g. via terminal commands or path traversal). " +
            "If the file remains inaccessible, explicitly report it as inaccessible—never claim to have read or inspected it, " +
            "and clearly distinguish verified contents, inferred information, and inaccessible files."
    } else null
    return ToolResult(success = false, output = "", errorMessage = msg, diagnosticHint = hint)
}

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
