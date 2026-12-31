package com.pocket.app.core.skills

import com.pocket.app.core.storage.BuiltinManifestManager
import com.pocket.app.core.storage.PocketPaths
import java.io.File

data class HarnessSkill(
    val command: String,        // e.g. "grill-me" -> invoked via /grill-me
    val title: String,
    val description: String,
    val filePath: String,
    val instructions: String,
    val isRuntimeAction: Boolean = false,
    val allowedTools: Set<String> = emptySet(),
    val readOnly: Boolean = false,
    val preferredModel: String = ""
)

data class ResolvedSkillPrompt(
    val skill: HarnessSkill,
    val effectivePrompt: String,
    val displayPrompt: String
)

data class MultiSkillResolution(
    val skills: List<HarnessSkill>,
    val effectivePrompt: String,
    val cleanedUserTask: String,
    val displayPrompt: String,
    val isPlanMode: Boolean,
    val isGrillMe: Boolean,
    val isCompactAction: Boolean,
    val runtimeActionCommand: String? = null,
    val allowedTools: Set<String> = emptySet(),
    val readOnly: Boolean = false,
    val preferredModel: String = ""
)

/**
 * Antigravity / Claude Code-style file-backed Skill Engine with Progressive Disclosure
 * and 3-tier precedence:
 * 1) Built-in defaults: `.pocket/pocket/builtin/skills/<name>/SKILL.md` (with `.manifest`/`.checksum`)
 * 2) Global user config & plugins: `.pocket/config/plugins/<id>/skills/` & `.pocket/config/skills/`
 * 3) Workspace overrides (highest priority): `.claude/skills/`, `.agents/skills/`, `.harness/skills/`
 */
class SkillEngine(
    private val workspaceDir: File,
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    val builtinSkillsDir: File = pocketPaths.builtinSkillsDir
    val globalSkillsDir: File = pocketPaths.skillsDir
    val globalPluginsDir: File = pocketPaths.pluginsDir
    val skillsDir: File = globalSkillsDir
    val legacyHarnessSkillsDir: File = File(workspaceDir, ".harness/skills")
    val agentsSkillsDir: File = File(workspaceDir, ".agents/skills")
    val claudeSkillsDir: File = File(workspaceDir, ".claude/skills")
    private val builtinManifestManager = BuiltinManifestManager(pocketPaths)

    @Volatile
    private var cachedSignature: String? = null

    @Volatile
    private var cachedSkills: List<HarnessSkill> = emptyList()

    init {
        seedBuiltInSkillsIfMissing()
    }

    fun invalidateCache() {
        cachedSignature = null
    }

    fun seedBuiltInSkillsIfMissing() {
        runCatching {
            globalSkillsDir.mkdirs()
            builtinManifestManager.syncBuiltInSkills(builtInSeeds.toList())
            val agentsFile = File(workspaceDir, "AGENTS.md")
            if (!agentsFile.exists()) {
                agentsFile.writeText(DEFAULT_AGENTS_MD.trimIndent() + "\n", Charsets.UTF_8)
            }
        }
    }

    fun listSkills(): List<HarnessSkill> {
        val pluginSkillDirs = discoverPluginSkillDirs()
        val sigDirs = buildList {
            add(builtinSkillsDir)
            addAll(pluginSkillDirs)
            add(globalSkillsDir)
            add(claudeSkillsDir)
            add(agentsSkillsDir)
            add(legacyHarnessSkillsDir)
        }.toTypedArray()
        val sig = PersonaEngine.computeDirSignature(*sigDirs)
        if (cachedSignature == sig && cachedSkills.isNotEmpty()) {
            return cachedSkills
        }
        val byCommand = LinkedHashMap<String, HarnessSkill>()

        // Tier 1 (lowest): Built-in skills in `.pocket/pocket/builtin/skills/<slug>/SKILL.md`
        loadSkillDirectory(builtinSkillsDir, ".pocket/pocket/builtin/skills", byCommand)

        // Tier 2a: Installed plugin bundle skills in `.pocket/config/plugins/<id>/skills/`
        pluginSkillDirs.forEach { dir ->
            val pluginName = dir.parentFile?.name ?: "plugin"
            loadSkillDirectory(dir, ".pocket/config/plugins/$pluginName/skills", byCommand)
        }

        // Tier 2b: Global user skills in `.pocket/config/skills/` (supports both `<slug>/SKILL.md` and flat `*.md`)
        loadSkillDirectory(globalSkillsDir, ".pocket/config/skills", byCommand)

        // Tier 3 (highest): Workspace-level overrides (`.claude/skills/`, `.agents/skills/`, `.harness/skills/`)
        loadNestedSkillDirs(claudeSkillsDir, ".claude/skills", byCommand)
        loadNestedSkillDirs(agentsSkillsDir, ".agents/skills", byCommand)
        loadSkillDirectory(legacyHarnessSkillsDir, ".harness/skills", byCommand)

        // Built-in runtime actions (Antigravity Dec 2026 parity)
        byCommand["compact"] = HarnessSkill(
            command = "compact",
            title = "Compact Context",
            description = "Summarize older chat history to keep context fast and focused",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["btw"] = HarnessSkill(
            command = "btw",
            title = "Side Question (/btw)",
            description = "Ask an ephemeral side question without polluting conversation history",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["fork"] = HarnessSkill(
            command = "fork",
            title = "Fork Conversation (/fork)",
            description = "Branch this conversation into a new thread with pre-fork file rollback protection",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["effort"] = HarnessSkill(
            command = "effort",
            title = "Thinking Effort (/effort)",
            description = "Set reasoning effort: /effort auto | low | medium | high | extra",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["theme"] = HarnessSkill(
            command = "theme",
            title = "Custom Themes (/theme)",
            description = "Switch or create custom color & wallpaper theme presets in .harness/themes/",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["swarm"] = HarnessSkill(
            command = "swarm",
            title = "Swarm Board (/swarm)",
            description = "Run parallel multi-agent workers collaborating on a shared message board",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["init"] = HarnessSkill(
            command = "init",
            title = "Initialize Blueprint (/init)",
            description = "Scan project stack and draft/diff CLAUDE.md & AGENTS.md safely",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["clear"] = HarnessSkill(
            command = "clear",
            title = "Clear Session (/clear)",
            description = "Reset active conversation messages while preserving saved memory & files",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["output-style"] = HarnessSkill(
            command = "output-style",
            title = "Output Style (/output-style)",
            description = "Switch Claude output style: default | explanatory | learning | concise | proactive",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["doctor"] = HarnessSkill(
            command = "doctor",
            title = "Harness Doctor (/doctor)",
            description = "Run prompt-audit & skill-doctor across CLAUDE.md, rules, skills, hooks & MCPs",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["cost"] = HarnessSkill(
            command = "cost",
            title = "Session Cost & Cache (/cost)",
            description = "Inspect prompt-cache hit rates, input/output tokens & estimated USD session cost",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["usage"] = HarnessSkill(
            command = "usage",
            title = "Usage & Quota Summary (/usage)",
            description = "Alias for /cost — view token, prompt-cache & provider health metrics",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["memory"] = HarnessSkill(
            command = "memory",
            title = "Auto-Memory (/memory)",
            description = "Inspect or save cross-worktree Auto-Memory (.harness/memory.md & topic files)",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )
        byCommand["schedule"] = HarnessSkill(
            command = "schedule",
            title = "Schedule Timer or Cron (/schedule)",
            description = "Schedule a one-shot timer or recurring background task under sandboxed guardrails",
            filePath = "(built-in runtime)",
            instructions = "",
            isRuntimeAction = true
        )

        val order = listOf(
            "grill-me", "plan", "init", "boost", "goal", "learn", "doctor", "cost", "output-style",
            "memory", "schedule", "btw", "fork", "effort", "theme", "swarm", "research", "customize",
            "review", "compact", "clear", "usage"
        )
        val sorted = byCommand.values.sortedWith(
            compareBy<HarnessSkill>(
                { val idx = order.indexOf(it.command); if (idx >= 0) idx else 100 },
                { it.command }
            )
        )
        cachedSignature = sig
        cachedSkills = sorted
        return sorted
    }

    private fun discoverPluginSkillDirs(): List<File> {
        val dirs = mutableListOf<File>()
        listOf(pocketPaths.builtinPluginsDir, globalPluginsDir).forEach { root ->
            root.takeIf { it.exists() && it.isDirectory }
                ?.listFiles { f -> f.isDirectory }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { pluginDir ->
                    val skillsSub = File(pluginDir, "skills")
                    if (skillsSub.exists() && skillsSub.isDirectory) {
                        dirs += skillsSub
                    }
                }
        }
        return dirs
    }

    private fun loadSkillDirectory(baseDir: File, relPrefix: String, target: MutableMap<String, HarnessSkill>) {
        loadNestedSkillDirs(baseDir, relPrefix, target)
    }

    private fun loadNestedSkillDirs(baseDir: File, relPrefix: String, target: MutableMap<String, HarnessSkill>) {
        baseDir.takeIf { it.exists() && it.isDirectory }?.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { entry ->
            if (entry.isDirectory) {
                val skillMd = File(entry, "SKILL.md")
                if (skillMd.exists() && skillMd.isFile) {
                    parseSkillFile(skillMd, "$relPrefix/${entry.name}/SKILL.md", overrideCommand = entry.name)?.let {
                        target[it.command.lowercase()] = it
                    }
                }
            } else if (entry.isFile && entry.extension.equals("md", ignoreCase = true)) {
                parseSkillFile(entry, "$relPrefix/${entry.name}")?.let {
                    target[it.command.lowercase()] = it
                }
            }
        }
    }

    fun findByCommand(command: String): HarnessSkill? {
        val norm = command.trim().removePrefix("/").lowercase()
        return listSkills().firstOrNull { it.command.equals(norm, ignoreCase = true) }
    }

    fun filterSkills(prefixAfterSlash: String): List<HarnessSkill> {
        val q = prefixAfterSlash.trim().lowercase()
        if (q.isEmpty()) return listSkills()
        return listSkills().filter {
            it.command.contains(q) || it.title.lowercase().contains(q) || it.description.lowercase().contains(q)
        }
    }

    /**
     * Progressive Skill Disclosure: compact catalog injected into the system prompt
     * with strict anti-false-positive and read-before-apply instructions.
     */
    fun buildCompactSkillIndex(): String {
        val skills = listSkills().filterNot { it.isRuntimeAction }
        if (skills.isEmpty()) return ""
        return buildString {
            appendLine("Available Skills (strictly on-demand via `use_skill(command)`):")
            appendLine("- Only load a skill when the user's request genuinely matches its trigger/purpose; do NOT activate skills on loose keyword overlap.")
            appendLine("- Read the complete skill instructions via `use_skill(command)` BEFORE applying it, follow its scope/restrictions, and NEVER claim a skill was used unless it was actually loaded and followed.")
            skills.take(12).forEach { sk ->
                val scopeTag = buildList {
                    if (sk.readOnly) add("read-only")
                    if (sk.allowedTools.isNotEmpty()) add("tools:${sk.allowedTools.joinToString(",")}")
                }.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { " [$it]" }.orEmpty()
                appendLine("- `/${sk.command}`$scopeTag: ${sk.description}")
            }
        }.trimEnd()
    }

    /**
     * Multi-Skill Composer Resolver: detects ALL `/skill` tokens anywhere in [rawInput] PLUS
     * any explicit composer chips in [attachedCommands] (e.g. `/grill-me` + `/plan` stacked together!).
     */
    fun resolveMultiPrompt(
        rawInput: String,
        attachedCommands: List<String> = emptyList()
    ): MultiSkillResolution? {
        val trimmed = rawInput.trim()
        val allSkills = listSkills()
        val matched = LinkedHashMap<String, HarnessSkill>()

        // 1) Explicit composer chips first (preserves user chip order)
        for (cmd in attachedCommands) {
            val norm = cmd.trim().removePrefix("/").lowercase()
            allSkills.firstOrNull { it.command.equals(norm, ignoreCase = true) }?.let {
                matched[it.command] = it
            }
        }

        // 2) Inline `/skill` tokens inside raw text
        val rangesToStrip = mutableListOf<IntRange>()
        if (trimmed.contains('/')) {
            SLASH_TOKEN_REGEX.findAll(trimmed).forEach { m ->
                val cmd = m.groupValues[1].lowercase()
                val found = allSkills.firstOrNull { it.command.equals(cmd, ignoreCase = true) }
                if (found != null) {
                    matched[found.command] = found
                    rangesToStrip.add(m.range)
                }
            }
        }

        if (matched.isEmpty()) return null

        val skillsList = matched.values.toList()
        val runtimeAction = skillsList.firstOrNull { it.isRuntimeAction }
        val isCompact = runtimeAction?.command == "compact" && skillsList.size == 1
        val nonRuntime = skillsList.filterNot { it.isRuntimeAction }

        var cleaned = trimmed
        for (range in rangesToStrip.sortedByDescending { it.first }) {
            cleaned = cleaned.removeRange(range)
        }
        cleaned = cleaned.replace(Regex("\\s{2,}"), " ").trim()

        val displayPrefix = attachedCommands
            .map { "/${it.trim().removePrefix("/")}" }
            .filterNot { trimmed.contains(it, ignoreCase = true) }
            .joinToString(" ")
        val displayPrompt = listOf(displayPrefix, trimmed).filter { it.isNotBlank() }.joinToString(" ").trim()

        if (runtimeAction != null && nonRuntime.isEmpty()) {
            return MultiSkillResolution(
                skills = skillsList,
                effectivePrompt = displayPrompt,
                cleanedUserTask = cleaned,
                displayPrompt = displayPrompt,
                isPlanMode = false,
                isGrillMe = false,
                isCompactAction = isCompact,
                runtimeActionCommand = runtimeAction.command
            )
        }

        val isPlan = nonRuntime.any { it.command.equals("plan", ignoreCase = true) }
        val isGrill = nonRuntime.any { it.command.equals("grill-me", ignoreCase = true) }
        val combinedReadOnly = isPlan || nonRuntime.any { it.readOnly }
        val combinedAllowedTools = nonRuntime.flatMap { it.allowedTools }.toSet()
        val resolvedPreferredModel = nonRuntime.firstNotNullOfOrNull { it.preferredModel.takeIf { m -> m.isNotBlank() } }.orEmpty()

        val effective = buildString {
            if (nonRuntime.size == 1) {
                val sk = nonRuntime.first()
                appendLine("[ACTIVE SKILL: /${sk.command} — ${sk.title}]")
                appendLine(sk.instructions.trim())
                appendLine("[END SKILL]")
            } else {
                appendLine("[ACTIVE SKILLS: ${nonRuntime.joinToString(" + ") { "/${it.command}" }}]")
                nonRuntime.forEachIndexed { idx, sk ->
                    appendLine("--- SKILL ${idx + 1}: /${sk.command} (${sk.title}) ---")
                    appendLine(sk.instructions.trim())
                }
                appendLine("[END SKILLS]")
            }
            if (isPlan) {
                appendLine()
                appendLine("[PLAN MODE GATE ACTIVE: Read-only inspection & `update_plan` are allowed. Do NOT apply mutating writes or shell edits until the user approves the plan.]")
            } else if (combinedReadOnly) {
                appendLine()
                appendLine("[READ-ONLY SKILL GATE ACTIVE: Inspection and analysis only — mutating writes require explicit user approval.]")
            }
            appendLine()
            append(
                if (cleaned.isNotBlank()) "User request: $cleaned"
                else "User invoked ${nonRuntime.joinToString(" + ") { "/${it.command}" }}. Begin by greeting briefly and starting the workflow."
            )
        }.trim()

        return MultiSkillResolution(
            skills = nonRuntime,
            effectivePrompt = effective,
            cleanedUserTask = cleaned,
            displayPrompt = displayPrompt,
            isPlanMode = isPlan,
            isGrillMe = isGrill,
            isCompactAction = false,
            allowedTools = combinedAllowedTools,
            readOnly = combinedReadOnly,
            preferredModel = resolvedPreferredModel
        )
    }

    /**
     * Backward-compatible single-skill resolver delegating to [resolveMultiPrompt].
     */
    fun resolvePrompt(rawInput: String): ResolvedSkillPrompt? {
        val multi = resolveMultiPrompt(rawInput) ?: return null
        val primary = multi.skills.firstOrNull() ?: return null
        return ResolvedSkillPrompt(
            skill = primary,
            effectivePrompt = multi.effectivePrompt,
            displayPrompt = multi.displayPrompt
        )
    }

    private fun parseSkillFile(
        file: File,
        relPath: String,
        overrideCommand: String? = null
    ): HarnessSkill? {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val rawName = overrideCommand ?: file.nameWithoutExtension
        val cmd = rawName.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
        var title = cmd.split('-', '_').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        var description = "Custom workspace skill (${file.name})"
        var allowedTools = emptySet<String>()
        var readOnly = false
        var preferredModel = ""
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
                        "read-only", "readonly" -> readOnly = value.equals("true", ignoreCase = true)
                        "model" -> if (value.isNotBlank()) preferredModel = value
                        "allowed-tools", "allowed_tools", "tools" -> {
                            allowedTools = value.removeSurrounding("[", "]")
                                .split(',', ' ')
                                .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
                                .filter { it.isNotBlank() }
                                .toSet()
                        }
                    }
                }
                body = body.substring(endIdx + 4).trim()
            }
        }
        return HarnessSkill(
            command = cmd,
            title = title,
            description = description,
            filePath = relPath,
            instructions = body,
            allowedTools = allowedTools,
            readOnly = readOnly,
            preferredModel = preferredModel
        )
    }

    companion object {
        private val SLASH_TOKEN_REGEX = Regex("(?:^|\\s)/([a-zA-Z][a-zA-Z0-9_:-]{1,48})(?=\\s|$)")

        private val DEFAULT_AGENTS_MD = """
            # Workspace Agent Instructions (AGENTS.md)

            Customize how Pocket behaves in this workspace:
            - Be concise, accurate, and grounded in tool output (never hallucinate facts or paths).
            - Use `web_search` / `deep_research` / `web_fetch` for general knowledge, products, and web docs; use `github_*` only for software repos.
            - For vague or multi-meaning prompts, clarify quickly with `ask_user` before acting.
            - Customize skills in `.harness/skills/` (or `.claude/skills/`, `.agents/skills/`), custom subagents in `.harness/agents/` (or `.claude/agents/`), and lifecycle hooks in `.harness/hooks.json`.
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
                2. Interview the user ONE question at a time using `ask_user` / `ask_question` (set `is_multi_select=true` whenever multiple choices can be combined) to walk down the design/planning tree (goal -> constraints -> architecture/approach -> edge cases -> deliverable).
                3. Every `ask_user` call MUST provide 2–4 concise options with your recommended answer FIRST prefixed with `(Recommended)`.
                4. Keep asking one crisp question per turn until all key decisions are resolved.
                5. Once aligned, call `update_plan` with a clear step-by-step checklist and confirm before executing major changes.
            """,
            "plan.md" to """
                ---
                title: Structured Plan
                description: Inspect context first, build an approval-gated step checklist, and wait for Proceed
                ---
                You are running the `/plan` skill (Antigravity / Claude Plan Mode).
                1. Inspect relevant workspace files (`file_list`, `file_read`) or run `web_search` / `deep_research` first so your plan is grounded in real facts.
                2. Call `update_plan` with 3–7 concrete, imperative steps.
                3. Present a concise summary of the plan (approach, files affected, risks, verification steps) and stop for user review — the user will tap "Proceed with Plan" when ready to execute.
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
                description: Inspect or customize AGENTS.md, memory, /skills, custom subagents & hooks.json
                ---
                You are running the `/customize` skill to help the user tailor how this harness works.
                1. Read `AGENTS.md`, `.harness/memory.md`, `.harness/hooks.json`, and list `.harness/skills/` and `.harness/agents/` using `file_list` / `file_read`.
                2. Show the user clearly which files control what:
                   - `AGENTS.md`: Global agent behavior, tone, and default rules for vague prompts
                   - `.harness/memory.md`: Durable personal facts & preferences
                   - `.harness/skills/<name>.md` (or `.claude/skills/`, `.agents/skills/`): Custom `/slash` commands
                   - `.harness/agents/<name>.md` (or `.claude/agents/`): Custom subagents with YAML `model:` routing
                   - `.harness/hooks.json`: Deterministic `PreToolUse` / `PostToolUse` guardrails & audit rules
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
            """,
            "boost.md" to """
                ---
                title: Boost Deep Reasoning (/boost)
                description: Multi-perspective deep analysis, strategic planning, devil's-advocate critique & rigorous verification
                ---
                You are running the `/boost` skill (Antigravity Deep Reasoning Boost).
                1. Decompose the problem from at least two independent architectural or analytical perspectives before committing.
                2. Ground every factual assumption by reading files, checking tests, or running `web_search` / `deep_research`.
                3. Stress-test edge cases, failure modes, and regressions explicitly; prefer `update_plan` for multi-step execution.
                4. Verify your final deliverable thoroughly before concluding.
            """,
            "learn.md" to """
                ---
                title: Learn & Persist Rule (/learn)
                description: Capture a correction, preference, or workflow lesson into AGENTS.md, memory, or a reusable skill
                ---
                You are running the `/learn` skill (Antigravity Persistent Learning).
                1. Identify the exact correction, rule, or reusable setup the user wants persisted.
                2. Decide the best home: durable user preference (`memory_save`), repo-wide instruction (`AGENTS.md`), or repeatable procedure (`.harness/skills/<slug>.md`).
                3. Confirm concisely what was saved and where so future sessions automatically follow it.
            """,
            "goal.md" to """
                ---
                title: Autonomous Goal Mode (/goal)
                description: Persistent end-to-end execution with plan tracking and strict verification until the goal is complete
                ---
                You are running the `/goal` skill (Antigravity Goal Mode).
                1. Establish clear done criteria and record a step checklist via `update_plan`.
                2. Execute systematically, inspecting errors and iterating until every step is genuinely verified.
                3. Do not stop early on partial progress—report exact verification results or concrete blockers.
            """
        )
    }
}
