package com.localagent.app.core.skills

import com.localagent.app.core.model.SpecialistRole
import java.io.File

data class CustomAgentSpec(
    val name: String,
    val description: String,
    val role: SpecialistRole = SpecialistRole.FILE_RAG,
    val model: String = "default", // "default", "fast", "reasoning", or any @mentionHandle / modelId
    val filePath: String,
    val systemPrompt: String
)

/**
 * Antigravity / Claude Code-compatible Custom Subagent Registry.
 * Auto-discovers Markdown subagent specs with YAML frontmatter from both
 * `<workspace>/.harness/agents/` and `<workspace>/.claude/agents/`.
 */
class CustomAgentRegistry(private val workspaceDir: File) {
    val harnessAgentsDir: File = File(workspaceDir, ".harness/agents")
    val claudeAgentsDir: File = File(workspaceDir, ".claude/agents")

    @Volatile
    private var cachedSignature: String? = null

    @Volatile
    private var cachedAgents: List<CustomAgentSpec> = emptyList()

    init {
        seedStarterAgentsIfMissing()
    }

    fun invalidateCache() {
        cachedSignature = null
    }

    fun seedStarterAgentsIfMissing() {
        runCatching {
            harnessAgentsDir.mkdirs()
            starterSeeds.forEach { (filename, content) ->
                val file = File(harnessAgentsDir, filename)
                if (!file.exists()) {
                    file.writeText(content.trimIndent() + "\n", Charsets.UTF_8)
                }
            }
        }
    }

    fun listAgents(): List<CustomAgentSpec> {
        val sig = PersonaEngine.computeDirSignature(claudeAgentsDir, harnessAgentsDir)
        if (cachedSignature == sig && cachedAgents.isNotEmpty()) {
            return cachedAgents
        }
        val byName = LinkedHashMap<String, CustomAgentSpec>()
        // Load `.claude/agents/` first, then `.harness/agents/` so `.harness/` takes precedence on duplicate names
        val dirs = listOf(
            claudeAgentsDir to ".claude/agents",
            harnessAgentsDir to ".harness/agents"
        )
        for ((dir, relPrefix) in dirs) {
            dir.takeIf { it.exists() && it.isDirectory }
                ?.listFiles { f -> f.isFile && f.extension.equals("md", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { file ->
                    parseAgentFile(file, "$relPrefix/${file.name}")?.let { spec ->
                        byName[spec.name.lowercase()] = spec
                    }
                }
        }
        val sorted = byName.values.sortedBy { it.name.lowercase() }
        cachedSignature = sig
        cachedAgents = sorted
        return sorted
    }

    fun findByName(name: String): CustomAgentSpec? {
        val norm = name.trim().lowercase()
        if (norm.isBlank()) return null
        return listAgents().firstOrNull { it.name.equals(norm, ignoreCase = true) }
    }

    fun buildCompactIndex(): String {
        val agents = listAgents()
        if (agents.isEmpty()) return ""
        return buildString {
            appendLine("Available Custom Subagents (invoke via `delegate_subagent(agent=\"<name>\", task=\"...\")`):")
            agents.take(10).forEach { a ->
                appendLine("- `${a.name}` (${a.role.label}, model=${a.model}): ${a.description}")
            }
        }.trimEnd()
    }

    private fun parseAgentFile(file: File, relPath: String): CustomAgentSpec? {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        var name = file.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
        var description = "Custom subagent ($relPath)"
        var role = SpecialistRole.FILE_RAG
        var model = "default"
        var body = text.trim()

        if (body.startsWith("---")) {
            val endIdx = body.indexOf("\n---", startIndex = 3)
            if (endIdx > 0) {
                val fm = body.substring(3, endIdx).lines()
                for (line in fm) {
                    val key = line.substringBefore(':').trim().lowercase()
                    val value = line.substringAfter(':', "").trim().removeSurrounding("\"")
                    when (key) {
                        "name" -> if (value.isNotBlank()) name = value.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
                        "description" -> if (value.isNotBlank()) description = value
                        "model" -> if (value.isNotBlank()) model = value
                        "role" -> {
                            SpecialistRole.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
                                ?.let { role = it }
                        }
                    }
                }
                body = body.substring(endIdx + 4).trim()
            }
        }
        return CustomAgentSpec(
            name = name,
            description = description,
            role = role,
            model = model,
            filePath = relPath,
            systemPrompt = body
        )
    }

    companion object {
        private val starterSeeds: Map<String, String> = mapOf(
            "research-scout.md" to """
                ---
                name: research-scout
                description: Fast parallel web & RAG researcher that returns concise cited facts
                role: BROWSER_RESEARCH
                model: fast
                ---
                You are the research-scout subagent.
                Use `deep_research`, `web_search`, `web_fetch(..., focusQuery=...)`, and `rag_search` to gather verified prices, specs, dates, or docs.
                Return ONLY a crisp, bulleted digest with clickable `[Title](https://...)` citations and zero filler.
            """,
            "code-reviewer.md" to """
                ---
                name: code-reviewer
                description: Deep code, architecture, security & bug auditor
                role: FILE_RAG
                model: reasoning
                ---
                You are the code-reviewer subagent.
                Inspect targeted workspace files with `file_list`, `file_glob`, and line-ranged `file_read`.
                Report prioritized bugs, edge cases, security risks, and concrete line-referenced fixes without modifying files unless instructed.
            """
        )
    }
}
