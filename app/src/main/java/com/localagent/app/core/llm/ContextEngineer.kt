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
 * Skill 1 from reference reel — Context Engineering ("so it sees what matters"):
 * 1. Lean system prompt
 * 2. Top-3 relevant RAG docs (excluding off-topic chunks)
 * 3. Only relevant enabled tool schemas (skips all 27 tool schemas on pure chat like "hello"!)
 * 4. Deduplicated recent chat history inside token budget
 * 5. The current question
 */
object ContextEngineer {

    private val categoryKeywords: Map<ToolCategory, List<String>> = mapOf(
        ToolCategory.FILES to listOf("file", "folder", "dir", "workspace", "read ", "write ", "create file", "save ", "edit ", "delete ", "remove ", "path", ".md", ".txt", ".json", ".kt", ".py"),
        ToolCategory.TERMINAL to listOf("terminal", "shell", "command", "run ", "exec", "ls", "pwd", "tree", "grep", "find ", "calc", "zip", "unzip", "termux", "script", "bash", "sh "),
        ToolCategory.BROWSER to listOf("http://", "https://", "www.", "browse", "browser", "website", "webpage", "open page", "url", "search online", "click", "web "),
        ToolCategory.GITHUB to listOf("github", "repo", "repository", "issue", "pull request", " pr ", "commit", "release", "renmar2418"),
        ToolCategory.MCP to listOf("note", "remember", "task", "todo", "reminder", "preference", "mcp", "memory"),
        ToolCategory.RAG to listOf("rag", "knowledge", "search doc", "indexed", "ingest", "document")
    )

    fun selectToolsForPrompt(
        prompt: String,
        history: List<ChatMessage>,
        enabledTools: List<ToolDefinition>,
        policy: PermissionPolicy,
        specialistRole: SpecialistRole? = null
    ): List<ToolDefinition> {
        val scoped = enabledTools.filter { def -> specialistRole == null || def.category in specialistRole.categories }
        if (!policy.smartContextEnabled || policy.executionStyle == ExecutionStyle.PLANNING) {
            return scoped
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

        if (matchedCategories.isEmpty()) {
            return emptyList()
        }
        return scoped.filter { it.category in matchedCategories }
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
        if (trimmed.length < 10) return RagContextPack("", 0)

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
            if (prev != null && prev.role == msg.role && prev.content == msg.content && msg.toolCalls.isEmpty()) {
                continue
            }
            out.add(msg)
        }
        return out
    }
}
