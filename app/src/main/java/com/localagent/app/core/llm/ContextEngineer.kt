package com.localagent.app.core.llm

import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.core.model.*
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.tools.ToolDefinition

data class RagContextPack(
    val block: String,
    val docCount: Int
)

/**
 * Dual-Tier Context Engineering:
 * - Omits all tool schemas on trivial pure greetings ("hello", "thanks") for instant prefill.
 * - Full LAN/Cloud tier attaches all enabled tools.
 * - Compact Local GGUF tier uses keyword categories + LocalEmbedder semantic top-K + core workspace tools
 *   so natural prompts like "Inspect MainActivity" or "Summarize my project" always get the right tools
 *   without bloating a 2048-token context window.
 */
object ContextEngineer {

    private val trivialChatRegex = Regex(
        "^(hi|hello|hey|yo|sup|good\\s+(morning|afternoon|evening)|thanks|thank\\s+you|thx|ok|okay|cool|great|bye|goodbye|how\\s+are\\s+you|who\\s+are\\s+you)[!.?\\s]*$",
        RegexOption.IGNORE_CASE
    )

    private val coreToolNames = setOf(
        "web_search", "web_fetch", "deep_research", "ask_user", "ask_question",
        "file_list", "file_read", "file_write", "file_edit", "file_search", "file_glob",
        "terminal_exec", "code_exec", "update_plan", "update_focus", "use_skill",
        "memory_search", "tool_search"
    )

    private val categoryKeywords: Map<ToolCategory, List<String>> = mapOf(
        ToolCategory.FILES to listOf("file", "folder", "dir", "workspace", "read ", "write ", "create file", "save ", "edit ", "delete ", "remove ", "path", ".md", ".txt", ".json", ".kt", ".py", "code", "project", "diff"),
        ToolCategory.TERMINAL to listOf("terminal", "shell", "command", "run ", "exec", "ls", "pwd", "tree", "grep", "find ", "calc", "zip", "unzip", "termux", "script", "bash", "sh ", "build", "compile", "test", "calculate", "compute", "csv", "parse json", "javascript", "algorithm"),
        ToolCategory.BROWSER to listOf("http://", "https://", "www.", "browse", "browser", "website", "webpage", "open page", "url", "search online", "click", "web ", "internet", "price", "how much", "cost", "specs", "compare", "research"),
        ToolCategory.GITHUB to listOf("github", "repo", "repository", "issue", "pull request", " pr ", "commit", "release", "renmar2418"),
        ToolCategory.MCP to listOf("note", "remember", "task", "todo", "reminder", "preference", "mcp", "memory"),
        ToolCategory.RAG to listOf("rag", "knowledge", "search doc", "indexed", "ingest", "document"),
        ToolCategory.ANDROID to listOf("clipboard", "copy", "paste", "share", "intent", "alarm", "timer", "android", "phone"),
        ToolCategory.HARNESS to listOf("plan", "delegate", "subagent", "memory", "agents.md", "claude.md", "skill", "hook", "custom", "forget", "artifact", "schedule", "timer", "cron", "worktree", "focus", "question")
    )

    fun isTrivialGreeting(prompt: String): Boolean {
        val trimmed = prompt.trim()
        return trimmed.length <= 28 && trivialChatRegex.matches(trimmed)
    }

    fun selectToolsForPrompt(
        prompt: String,
        history: List<ChatMessage>,
        enabledTools: List<ToolDefinition>,
        policy: PermissionPolicy,
        specialistRole: SpecialistRole? = null,
        isCompactTier: Boolean = true,
        unlockedDeferredTools: Set<String> = emptySet()
    ): List<ToolDefinition> {
        val scoped = enabledTools.filter { def -> specialistRole == null || def.category in specialistRole.categories }
        if (scoped.isEmpty()) return emptyList()
        if (!policy.smartContextEnabled || policy.executionStyle == ExecutionStyle.PLANNING) {
            return scoped
        }

        // Trivial greetings skip tool schemas completely for 0ms tool-prefill overhead
        if (isTrivialGreeting(prompt) && history.takeLast(4).none { it.role == ChatRole.TOOL }) {
            return emptyList()
        }

        // High-context LAN / Cloud models receive the full enabled toolset unless progressiveCloudTools is enabled
        if (!isCompactTier && !policy.progressiveCloudTools) {
            return scoped
        }

        // Progressive Cloud Tool Search mode (Claude Code deferred tool loading):
        // Pin deterministic sorted Core Tier first (preserves prompt-cache prefix) + explicitly unlocked/recent tools!
        if (!isCompactTier && policy.progressiveCloudTools) {
            val recentToolNames = history.takeLast(8).mapNotNull { it.toolName }.toSet()
            val core = scoped.filter { it.name in coreToolNames }.sortedBy { it.name }
            val unlocked = scoped
                .filter { (it.name in unlockedDeferredTools || it.name in recentToolNames) && it.name !in coreToolNames }
                .sortedBy { it.name }
            return (core + unlocked).distinctBy { it.name }
        }

        val lower = prompt.lowercase()
        val matchedCategories = mutableSetOf<ToolCategory>()
        for ((cat, kws) in categoryKeywords) {
            if (kws.any { lower.contains(it) }) {
                matchedCategories.add(cat)
            }
        }
        // Keep tools attached while continuing an active tool-calling turn
        val recentToolCats = history.takeLast(4).mapNotNull { msg ->
            msg.toolName?.let { tn -> scoped.firstOrNull { it.name == tn }?.category }
        }
        matchedCategories.addAll(recentToolCats)

        if (matchedCategories.isNotEmpty()) {
            // Always allow HARNESS meta-tools and any explicitly unlocked tools alongside matched categories
            val categoryTools = scoped.filter {
                it.category in matchedCategories ||
                    it.category == ToolCategory.HARNESS ||
                    it.name in unlockedDeferredTools
            }
            return categoryTools.distinctBy { it.name }
        }

        // No explicit keyword matched on a substantive prompt -> semantic top-K via LocalEmbedder + core tools!
        val queryVec = LocalEmbedder.embed(prompt)
        val semanticMatches = scoped
            .map { def ->
                val toolText = "${def.name.replace('_', ' ')} ${def.category.label} ${def.description}"
                val score = LocalEmbedder.cosineSimilarity(queryVec, LocalEmbedder.embed(toolText))
                def to score
            }
            .filter { it.second >= 0.14 }
            .sortedByDescending { it.second }
            .take(5)
            .map { it.first }

        val coreMatches = if (prompt.trim().length >= 16) {
            scoped.filter { it.name in coreToolNames || it.name in unlockedDeferredTools }
        } else {
            scoped.filter { it.name in unlockedDeferredTools }
        }

        return (coreMatches + semanticMatches).distinctBy { it.name }
    }

    /**
     * Compact 1-line summary of deferred tool categories available via `tool_search`,
     * placed in the prompt when `progressiveCloudTools` is active so the model knows what
     * niche tools exist without paying thousands of static schema tokens.
     */
    fun buildDeferredToolSummary(
        allEnabledTools: List<ToolDefinition>,
        attachedTools: List<ToolDefinition>
    ): String {
        val attachedNames = attachedTools.map { it.name }.toSet()
        val deferred = allEnabledTools.filter { it.name !in attachedNames }
        if (deferred.isEmpty()) return ""
        val byCat = deferred.groupBy { it.category }
            .entries
            .sortedBy { it.key.ordinal }
            .joinToString(", ") { (cat, list) -> "${cat.label} (${list.size})" }
        return "Deferred tools available on demand via `tool_search(query)`: $byCat."
    }

    fun buildRagContextBlock(
        prompt: String,
        ragEngine: HybridRagEngine?,
        policy: PermissionPolicy,
        minCosine: Double = 0.20,
        maxTokens: Int = 500
    ): RagContextPack {
        if (!policy.smartContextEnabled || !policy.toggles.ragEnabled || ragEngine == null) {
            return RagContextPack("", 0)
        }
        val trimmed = prompt.trim()
        if (trimmed.length < 10 || isTrivialGreeting(trimmed)) return RagContextPack("", 0)

        val hits = ragEngine.search(trimmed, topK = 3, tokenBudget = maxTokens)
            .filter { it.cosineScore >= minCosine || it.keywordRank != null }
            .distinctBy { it.content.trim() }

        if (hits.isEmpty()) return RagContextPack("", 0)

        val joined = hits.joinToString("\n\n") { h ->
            "[Doc: ${h.docTitle}]\n${h.content}"
        }
        val framed = GuardrailsEngine.frameUntrustedContent("local_rag", joined)
        return RagContextPack(
            block = "Relevant local knowledge base context:\n$framed",
            docCount = hits.size
        )
    }

    fun deduplicateHistory(messages: List<ChatMessage>): List<ChatMessage> {
        if (messages.size <= 1) return messages
        val out = mutableListOf<ChatMessage>()
        for (msg in messages) {
            val prev = out.lastOrNull()
            if (prev != null && prev.role == msg.role && prev.content == msg.content && msg.toolCalls.isEmpty() && msg.role != ChatRole.TOOL) {
                continue
            }
            out.add(msg)
        }
        return out
    }

    /**
     * Stale-Turn & Intra-Turn Observation Masking (Component 8: Context Management):
     * - Condenses oversized `ChatRole.TOOL` outputs from older completed turns (`idx < activeTurnUserIdx`)
     * - ALSO condenses older oversized `ChatRole.TOOL` outputs within a long active turn when more than
     *   [keepRecentActiveToolOutputs] tool observations accumulate in one loop, keeping the newest tool
     *   results 100% full-detail while preserving titles, URLs, prices, and `.harness/scratch/` links.
     */
    fun maskStaleToolObservations(
        messages: List<ChatMessage>,
        maxStaleChars: Int = 650,
        keepRecentActiveToolOutputs: Int = 3
    ): List<ChatMessage> {
        if (messages.size <= 2) return messages
        val activeTurnUserIdx = messages.indexOfLast { it.role == ChatRole.USER }
        if (activeTurnUserIdx < 0) return messages

        val activeToolIndices = messages.indices.filter { it > activeTurnUserIdx && messages[it].role == ChatRole.TOOL }
        val protectedActiveToolIndices = activeToolIndices.takeLast(keepRecentActiveToolOutputs.coerceAtLeast(1)).toSet()

        return messages.mapIndexed { idx, msg ->
            val isPriorTurnTool = idx < activeTurnUserIdx && msg.role == ChatRole.TOOL
            val isStaleActiveTool = idx > activeTurnUserIdx && msg.role == ChatRole.TOOL && idx !in protectedActiveToolIndices
            if ((isPriorTurnTool || isStaleActiveTool) && msg.content.length > maxStaleChars) {
                val keepLines = msg.content.lines()
                    .map { it.trim() }
                    .filter { line ->
                        line.isNotEmpty() &&
                            !line.startsWith("<untrusted_data") &&
                            !line.startsWith("</untrusted_data>") &&
                            !line.startsWith("[SECURITY REMINDER")
                    }
                val pinned = keepLines.filter {
                    it.startsWith("TITLE:") ||
                        it.startsWith("URL:") ||
                        it.startsWith("- Price:") ||
                        it.startsWith("- Offer Price:") ||
                        it.startsWith("- Product:") ||
                        it.startsWith("File:") ||
                        it.contains(".harness/scratch/")
                }.take(5)
                val head = keepLines.filterNot { it in pinned }.take(3)
                val label = if (isPriorTurnTool) "Prior turn" else "Earlier step"
                val digest = buildString {
                    appendLine("[$label ${msg.toolName ?: "tool"} summary (${msg.content.length} chars condensed)]:")
                    (pinned + head).forEach { appendLine(it.take(160)) }
                }.trimEnd()
                msg.copy(content = digest)
            } else {
                msg
            }
        }
    }
}
