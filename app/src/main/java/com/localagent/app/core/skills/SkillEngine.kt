package com.localagent.app.core.skills

import java.io.File

data class HarnessSkill(
    val command: String,        // e.g. "grill-me" -> invoked via /grill-me
    val title: String,
    val description: String,
    val filePath: String,
    val instructions: String,
    val isRuntimeAction: Boolean = false
)

data class ResolvedSkillPrompt(
    val skill: HarnessSkill,
    val effectivePrompt: String,
    val displayPrompt: String
)

/**
 * Antigravity / Claude Code-style file-backed Skill Engine.
 * Seeds built-in skills into `<workspace>/.harness/skills/` and auto-discovers
 * any custom `.md` skill files created or edited by the user.
 */
class SkillEngine(private val workspaceDir: File) {
    val skillsDir: File = File(workspaceDir, ".harness/skills")

    init {
        seedBuiltInSkillsIfMissing()
    }

    fun seedBuiltInSkillsIfMissing() {
        runCatching {
            skillsDir.mkdirs()
            builtInSeeds.forEach { (filename, content) ->
                val file = File(skillsDir, filename)
                if (!file.exists()) {
                    file.writeText(content.trimIndent() + "\n", Charsets.UTF_8)
                }
            }
            val agentsFile = File(workspaceDir, "AGENTS.md")
            if (!agentsFile.exists()) {
                agentsFile.writeText(DEFAULT_AGENTS_MD.trimIndent() + "\n", Charsets.UTF_8)
            }
        }
    }

    fun listSkills(): List<HarnessSkill> {
        val loaded = mutableListOf<HarnessSkill>()
        skillsDir.takeIf { it.exists() && it.isDirectory }
            ?.listFiles { f -> f.isFile && f.extension.equals("md", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            ?.forEach { file ->
                parseSkillFile(file)?.let { loaded.add(it) }
            }

        // Built-in runtime action: /compact
        loaded.add(
            HarnessSkill(
                command = "compact",
                title = "Compact Context",
                description = "Summarize older chat history to keep context fast and focused",
                filePath = "(built-in runtime)",
                instructions = "",
                isRuntimeAction = true
            )
        )

        val order = listOf("grill-me", "plan", "research", "customize", "review", "compact")
        return loaded.sortedWith(
            compareBy<HarnessSkill>(
                { val idx = order.indexOf(it.command); if (idx >= 0) idx else 100 },
                { it.command }
            )
        )
    }

    fun filterSkills(prefixAfterSlash: String): List<HarnessSkill> {
        val q = prefixAfterSlash.trim().lowercase()
        if (q.isEmpty()) return listSkills()
        return listSkills().filter {
            it.command.contains(q) || it.title.lowercase().contains(q) || it.description.lowercase().contains(q)
        }
    }

    /**
     * Detects `/skill-name` either at the start or anywhere inside the prompt (like Antigravity `/grill-me`).
     */
    fun resolvePrompt(rawInput: String): ResolvedSkillPrompt? {
        val trimmed = rawInput.trim()
        if (!trimmed.contains('/')) return null
        val skills = listSkills()
        val match = SLASH_TOKEN_REGEX.findAll(trimmed).firstNotNullOfOrNull { m ->
            val cmd = m.groupValues[1].lowercase()
            skills.firstOrNull { it.command.equals(cmd, ignoreCase = true) }?.let { it to m }
        } ?: return null

        val (skill, regexMatch) = match
        if (skill.isRuntimeAction) {
            return ResolvedSkillPrompt(skill = skill, effectivePrompt = trimmed, displayPrompt = trimmed)
        }

        val cleanedUserTask = trimmed.removeRange(regexMatch.range).replace(Regex("\\s{2,}"), " ").trim()
        val effective = buildString {
            appendLine("[ACTIVE SKILL: /${skill.command} — ${skill.title}]")
            appendLine(skill.instructions.trim())
            appendLine("[END SKILL]")
            appendLine()
            append(if (cleanedUserTask.isNotBlank()) "User request: $cleanedUserTask" else "User invoked /${skill.command}. Begin by greeting briefly and starting the skill workflow.")
        }.trim()

        return ResolvedSkillPrompt(
            skill = skill,
            effectivePrompt = effective,
            displayPrompt = trimmed
        )
    }

    private fun parseSkillFile(file: File): HarnessSkill? {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val cmd = file.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
        var title = cmd.split('-', '_').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        var description = "Custom workspace skill (${file.name})"
        var body = text.trim()

        if (body.startsWith("---")) {
            val endIdx = body.indexOf("\n---", startIndex = 3)
            if (endIdx > 0) {
                val fm = body.substring(3, endIdx).lines()
                for (line in fm) {
                    val key = line.substringBefore(':').trim().lowercase()
                    val value = line.substringAfter(':', "").trim().removeSurrounding("\"")
                    when (key) {
                        "title", "name" -> if (value.isNotBlank()) title = value
                        "description" -> if (value.isNotBlank()) description = value
                    }
                }
                body = body.substring(endIdx + 4).trim()
            }
        }
        return HarnessSkill(
            command = cmd,
            title = title,
            description = description,
            filePath = ".harness/skills/${file.name}",
            instructions = body
        )
    }

    companion object {
        private val SLASH_TOKEN_REGEX = Regex("(?:^|\\s)/([a-zA-Z][a-zA-Z0-9_-]{1,30})(?=\\s|$)")

        private val DEFAULT_AGENTS_MD = """
            # Workspace Agent Instructions (AGENTS.md)

            Customize how AI Assistant Local behaves in this workspace:
            - Be concise, accurate, and grounded in tool output (never hallucinate facts or paths).
            - Use `web_search` / `web_fetch` for general knowledge, products, and web docs; use `github_*` only for software repos.
            - For vague or multi-meaning prompts, clarify quickly with `ask_user` before acting.
            - Edit `.harness/skills/*.md` to add or tune your own `/slash` skills.
        """

        private val builtInSeeds: Map<String, String> = mapOf(
            "grill-me.md" to """
                ---
                title: Grill Me (Goal & Plan Interview)
                description: Interview me one question at a time until goal, constraints & plan are aligned
                ---
                You are running the `/grill-me` skill (Antigravity / Claude style alignment interview).
                Rules:
                1. First, inspect any relevant workspace files or run 1 quick `web_search` if the answer can be verified directly — do NOT ask questions you can already answer from tools.
                2. Interview the user ONE question at a time using the `ask_user` tool to walk down the design/planning tree (goal -> constraints -> architecture/approach -> edge cases -> deliverable).
                3. Every `ask_user` call MUST provide 2–4 concise options with your recommended answer FIRST prefixed with `(Recommended)`.
                4. Keep asking one crisp question per turn until all key decisions are resolved.
                5. Once aligned, call `update_plan` with a clear step-by-step checklist and confirm before executing major changes.
            """,
            "plan.md" to """
                ---
                title: Structured Plan
                description: Inspect context first, build a step-by-step plan checklist, and confirm before acting
                ---
                You are running the `/plan` skill.
                1. Inspect relevant workspace files (`file_list`, `file_read`) or run `web_search` first so your plan is grounded in real facts.
                2. Call `update_plan` with 3–7 concrete, imperative steps.
                3. Present a concise summary of the plan (risks, files affected, verification steps) and call `ask_user` to ask whether to proceed or adjust before modifying files.
            """,
            "research.md" to """
                ---
                title: Deep Web & RAG Research
                description: Multi-angle parallel web search, JSON-LD price/spec extraction & cited synthesis
                ---
                You are running the `/research` skill.
                1. Prefer calling `deep_research(topic, queries=[...], maxPages=3)` in ONE fast parallel call (or batch parallel `web_search` + `web_fetch(..., focusQuery=...)` calls together).
                2. Cross-check prices, currencies, dates, and specs from `[STRUCTURED PAGE FACTS]` and extracted passages. Never fabricate numbers or URLs.
                3. Synthesize a crisp Markdown summary with bullet points or a comparison table and clickable `[Source Title](https://...)` citations.
            """,
            "customize.md" to """
                ---
                title: Customize Harness & Files
                description: Inspect or customize AGENTS.md, persistent memory, and custom /skills files
                ---
                You are running the `/customize` skill to help the user tailor how this harness handles vague instructions, style, and workflows.
                1. Read `AGENTS.md`, `.harness/memory.md`, and list `.harness/skills/` using `file_list` / `file_read`.
                2. Show the user clearly which files control what:
                   - `AGENTS.md`: Global agent behavior, tone, and default rules for vague prompts
                   - `.harness/memory.md`: Durable personal facts & preferences
                   - `.harness/skills/<name>.md`: Custom `/slash` commands
                3. Ask via `ask_user` which file or behavior they want to customize, then apply surgical edits with `file_edit` / `file_write`.
            """,
            "review.md" to """
                ---
                title: Code & Design Review
                description: Audit workspace files for bugs, system design flaws, security, and UI/UX issues
                ---
                You are running the `/review` skill.
                1. Inspect the targeted workspace files using `file_list`, `file_glob`, and line-ranged `file_read`.
                2. Audit systematically across: correctness/bugs, system software design, security guardrails, and UI/UX clarity.
                3. Return prioritized findings with exact file paths, line references, and concrete fixes — do not modify files unless the user asks.
            """
        )
    }
}
