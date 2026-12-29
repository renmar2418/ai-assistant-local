package com.localagent.app.core.llm

import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.tools.BrowserController
import com.localagent.app.core.tools.FileAccessManager
import com.localagent.app.core.tools.TerminalSessionManager
import com.localagent.app.core.tools.ToolExecutionContext
import com.localagent.app.core.tools.ToolRegistry
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

enum class ContextPinType(val prefix: String, val badge: String) {
    FILE("@file", "File"),
    FOLDER("@folder", "Folder"),
    BROWSER("@browser", "Browser"),
    TERMINAL("@terminal", "CLI"),
    URL("@url", "URL"),
    RAG_DOC("@rag", "RAG"),
    MEMORY("@memory", "Memory"),
    CONVERSATION("@conversation", "Chat"),
    RULE("@rule", "Rule"),
    MCP("@mcp", "MCP")
}

data class ComposerContextPin(
    val id: String,
    val type: ContextPinType,
    val label: String,
    val value: String
)

data class ResolvedContextPins(
    val block: String,
    val resolvedLabels: List<String>
)

/**
 * Full Cursor / Cline-style `@`-Context Pin Resolver:
 * Pre-injects grounded `@file`, `@folder`, `@browser`, `@terminal`, `@url`, `@rag`, and `@memory`
 * context directly into the user's turn so the model answers in fewer round-trips.
 */
class ContextPinResolver(
    private val workspaceDir: File,
    private val fileAccessManager: FileAccessManager,
    private val terminalManager: TerminalSessionManager,
    private val browserController: BrowserController,
    private val ragEngine: HybridRagEngine,
    private val toolRegistry: ToolRegistry,
    private val conversationLookup: (String) -> String = { "" },
    private val mcpSummaryLookup: (String) -> String = { "" }
) {
    suspend fun resolvePins(
        pins: List<ComposerContextPin>,
        policy: PermissionPolicy,
        userQuery: String,
        maxCharsPerPin: Int = 4500
    ): ResolvedContextPins {
        if (pins.isEmpty()) return ResolvedContextPins("", emptyList())
        val sections = mutableListOf<String>()
        val labels = mutableListOf<String>()

        for (pin in pins.distinctBy { "${it.type}:${it.value}" }.take(6)) {
            val content = when (pin.type) {
                ContextPinType.FILE -> resolveFilePin(pin.value, policy, maxCharsPerPin)
                ContextPinType.FOLDER -> resolveFolderPin(pin.value, policy, maxCharsPerPin)
                ContextPinType.BROWSER -> resolveBrowserPin(maxCharsPerPin)
                ContextPinType.TERMINAL -> resolveTerminalPin(maxCharsPerPin)
                ContextPinType.URL -> resolveUrlPin(pin.value, policy, userQuery, maxCharsPerPin)
                ContextPinType.RAG_DOC -> resolveRagPin(pin.value, userQuery, maxCharsPerPin)
                ContextPinType.MEMORY -> resolveMemoryPin(maxCharsPerPin)
                ContextPinType.CONVERSATION -> resolveConversationPin(pin.value, maxCharsPerPin)
                ContextPinType.RULE -> resolveRulePin(pin.value, maxCharsPerPin)
                ContextPinType.MCP -> resolveMcpPin(pin.value, maxCharsPerPin)
            }
            if (content.isNotBlank()) {
                labels.add(pin.label)
                sections.add(
                    buildString {
                        appendLine("<pinned_context type=\"${pin.type.name.lowercase()}\" label=\"${pin.label}\">")
                        appendLine(content.take(maxCharsPerPin).trim())
                        append("</pinned_context>")
                    }
                )
            }
        }
        return ResolvedContextPins(
            block = sections.joinToString("\n\n"),
            resolvedLabels = labels
        )
    }

    private fun resolveConversationPin(threadId: String, maxChars: Int): String {
        val summary = conversationLookup(threadId).trim()
        return if (summary.isNotBlank()) summary.take(maxChars)
        else "(Referenced conversation '$threadId' has no saved messages.)"
    }

    private fun resolveRulePin(ruleQuery: String, maxChars: Int): String {
        val q = ruleQuery.trim()
        val rules = com.localagent.app.core.skills.UnifiedRulesAndMemoryEngine.listDiscoveredRules(workspaceDir)
        val matched = rules.firstOrNull {
            it.id.equals(q, ignoreCase = true) ||
                it.name.equals(q, ignoreCase = true) ||
                it.relativePath.equals(q, ignoreCase = true) ||
                it.relativePath.endsWith("/$q.md", ignoreCase = true)
        }
        return if (matched != null) {
            "[Rule: ${matched.relativePath} · trigger=${matched.trigger.name}]\n${matched.content}".take(maxChars)
        } else if (rules.isEmpty()) {
            "(No workspace rules found.)"
        } else {
            "Rule '$q' not found. Available rules: ${rules.joinToString(", ") { it.relativePath }}"
        }
    }

    private fun resolveMcpPin(serverOrQuery: String, maxChars: Int): String {
        val summary = mcpSummaryLookup(serverOrQuery.trim()).trim()
        return if (summary.isNotBlank()) summary.take(maxChars)
        else "(No connected MCP tools/resources matched '$serverOrQuery'.)"
    }

    private fun resolveFilePin(path: String, policy: PermissionPolicy, maxChars: Int): String {
        val res = fileAccessManager.readTextFromSafOrLocal(path, policy.allFilesAccessEnabled)
        return res.getOrElse { err -> "Could not read file '$path': ${err.message}" }.take(maxChars)
    }

    private fun resolveFolderPin(path: String, policy: PermissionPolicy, maxChars: Int): String {
        val dir = if (path.isBlank() || path == "." || path == "/") {
            workspaceDir
        } else {
            fileAccessManager.resolveLocalFile(path, policy.allFilesAccessEnabled).getOrElse { err ->
                return "Access denied for folder '$path': ${err.message ?: "outside authorized workspace"}"
            }
        }
        if (!dir.exists() || !dir.isDirectory) return "Folder not found: $path"
        val entries = dir.listFiles()
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            ?.take(80)
            .orEmpty()
        return buildString {
            appendLine("Directory listing for ${path.ifBlank { "." }} (${entries.size} entries):")
            entries.forEach { f ->
                val tag = if (f.isDirectory) "[DIR]" else "${f.length()}B"
                appendLine("- ${f.name} ($tag)")
            }
        }.take(maxChars)
    }

    private suspend fun resolveBrowserPin(maxChars: Int): String {
        val ui = browserController.uiState.value
        val live = browserController.readPageText().getOrNull()
        val body = live?.takeIf {
            !it.startsWith("Built-in browser tab is not attached") &&
                !it.startsWith("Built-in browser WebView is unavailable")
        } ?: ui.lastExtractedText
        return buildString {
            appendLine("Active Browser URL: ${ui.currentUrl}")
            appendLine("Title: ${ui.title}")
            if (body.isNotBlank()) {
                appendLine()
                append(body)
            } else {
                append("(No webpage text extracted yet.)")
            }
        }.take(maxChars)
    }

    private fun resolveTerminalPin(maxChars: Int): String {
        val lines = terminalManager.lines.value.takeLast(60)
        if (lines.isEmpty()) return "Terminal is currently empty (cwd: ${terminalManager.cwd()})."
        return buildString {
            appendLine("Recent CLI output (cwd: ${terminalManager.cwd()}):")
            lines.forEach { l ->
                val prefix = if (l.isError) "[ERR] " else ""
                appendLine("$prefix${l.text}")
            }
        }.take(maxChars)
    }

    private suspend fun resolveUrlPin(
        url: String,
        policy: PermissionPolicy,
        focusQuery: String,
        maxChars: Int
    ): String {
        val cleanUrl = url.trim().let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
        }
        val fetchTool = toolRegistry.get("web_fetch") ?: return "web_fetch tool unavailable for $cleanUrl"
        val args = buildJsonObject {
            put("url", cleanUrl)
            if (focusQuery.isNotBlank()) put("focusQuery", focusQuery.take(180))
            put("maxChars", maxChars)
        }.toString()
        val res = runCatching {
            fetchTool.execute(args, ToolExecutionContext("pin-url", policy))
        }.getOrNull()
        return if (res != null && res.success) {
            res.output.take(maxChars)
        } else {
            "Failed to fetch $cleanUrl: ${res?.errorMessage ?: "error"}"
        }
    }

    private fun resolveRagPin(docTitleOrCollection: String, userQuery: String, maxChars: Int): String {
        val trimmed = docTitleOrCollection.trim()
        val collections = runCatching { ragEngine.listCollections() }.getOrDefault(emptyList())
        val isCollection = trimmed.isNotEmpty() && collections.any { it.equals(trimmed, ignoreCase = true) }
        val matchedCollection = if (isCollection) collections.first { it.equals(trimmed, ignoreCase = true) } else null
        val q = if (matchedCollection != null) {
            userQuery.ifBlank { matchedCollection }
        } else {
            listOf(trimmed, userQuery).filter { it.isNotBlank() }.joinToString(" ")
        }
        val hits = ragEngine.search(q.ifBlank { trimmed }, topK = 5, collection = matchedCollection)
        if (hits.isEmpty()) {
            return if (matchedCollection != null) "No matching RAG chunks found in collection '$matchedCollection'."
            else "No matching RAG chunks found for '$docTitleOrCollection'."
        }
        return hits.joinToString("\n\n") { h ->
            "[${h.docTitle} · score=${"%.2f".format(h.rrfScore)}]\n${h.content}"
        }.take(maxChars)
    }

    private fun resolveMemoryPin(maxChars: Int): String {
        val sections = listOf(
            File(workspaceDir, "AGENTS.md"),
            File(workspaceDir, ".harness/memory.md")
        ).mapNotNull { f ->
            if (f.exists() && f.isFile) {
                val txt = runCatching { f.readText(Charsets.UTF_8).trim() }.getOrDefault("")
                if (txt.isNotBlank()) "[${f.name}]\n$txt" else null
            } else null
        }
        return if (sections.isEmpty()) "No AGENTS.md or .harness/memory.md content yet."
        else sections.joinToString("\n\n").take(maxChars)
    }

    companion object {
        private val INLINE_URL_PIN_REGEX = Regex("@url:(https?://\\S+)", RegexOption.IGNORE_CASE)
        private val INLINE_RAG_PIN_REGEX = Regex("@rag:([\\w.-]+)", RegexOption.IGNORE_CASE)
        private val INLINE_RULE_PIN_REGEX = Regex("@rule:([\\w./-]+)", RegexOption.IGNORE_CASE)
        private val INLINE_MCP_PIN_REGEX = Regex("@mcp:([\\w.:-]+)", RegexOption.IGNORE_CASE)

        fun extractInlineContextPins(
            rawPrompt: String,
            availableFiles: List<String> = emptyList()
        ): Pair<String, List<ComposerContextPin>> {
            var cleaned = rawPrompt
            val pins = mutableListOf<ComposerContextPin>()

            INLINE_URL_PIN_REGEX.findAll(rawPrompt).forEach { m ->
                val u = m.groupValues[1].trimEnd('.', ',', ')')
                pins.add(ComposerContextPin("url-$u", ContextPinType.URL, "@url:${u.removePrefix("https://").removePrefix("http://").take(26)}", u))
                cleaned = cleaned.replace(m.value, "")
            }
            INLINE_RAG_PIN_REGEX.findAll(rawPrompt).forEach { m ->
                val col = m.groupValues[1].trim()
                if (col.isNotEmpty()) {
                    pins.add(ComposerContextPin("rag-$col", ContextPinType.RAG_DOC, "@rag:$col", col))
                    cleaned = cleaned.replace(m.value, "")
                }
            }
            INLINE_RULE_PIN_REGEX.findAll(rawPrompt).forEach { m ->
                val r = m.groupValues[1].trim()
                if (r.isNotEmpty()) {
                    pins.add(ComposerContextPin("rule-$r", ContextPinType.RULE, "@rule:$r", r))
                    cleaned = cleaned.replace(m.value, "")
                }
            }
            INLINE_MCP_PIN_REGEX.findAll(rawPrompt).forEach { m ->
                val s = m.groupValues[1].trim()
                if (s.isNotEmpty()) {
                    pins.add(ComposerContextPin("mcp-$s", ContextPinType.MCP, "@mcp:$s", s))
                    cleaned = cleaned.replace(m.value, "")
                }
            }
            if (Regex("(?:^|\\s)@browser(?=\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) {
                pins.add(ComposerContextPin("browser", ContextPinType.BROWSER, "@browser", "browser"))
                cleaned = cleaned.replace(Regex("(?:^|\\s)@browser(?=\\s|$)", RegexOption.IGNORE_CASE), " ")
            }
            if (Regex("(?:^|\\s)@terminal(?=\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) {
                pins.add(ComposerContextPin("terminal", ContextPinType.TERMINAL, "@terminal", "terminal"))
                cleaned = cleaned.replace(Regex("(?:^|\\s)@terminal(?=\\s|$)", RegexOption.IGNORE_CASE), " ")
            }
            if (Regex("(?:^|\\s)@memory(?=\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) {
                pins.add(ComposerContextPin("memory", ContextPinType.MEMORY, "@memory", "memory"))
                cleaned = cleaned.replace(Regex("(?:^|\\s)@memory(?=\\s|$)", RegexOption.IGNORE_CASE), " ")
            }
            for (path in availableFiles) {
                val token = "@$path"
                if (cleaned.contains(token)) {
                    pins.add(ComposerContextPin("file-$path", ContextPinType.FILE, "@${path.substringAfterLast('/')}", path))
                    cleaned = cleaned.replace(token, " ")
                }
            }
            return cleaned.replace(Regex("\\s{2,}"), " ").trim() to pins
        }
    }
}
