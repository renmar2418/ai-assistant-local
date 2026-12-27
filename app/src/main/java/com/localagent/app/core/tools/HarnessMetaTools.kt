package com.localagent.app.core.tools

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LocalEmbedder
import com.localagent.app.core.model.*
import com.localagent.app.core.skills.CustomAgentRegistry
import com.localagent.app.core.skills.SkillEngine
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/**
 * Harness Meta-Tools that turn a raw chatbot into a true agentic harness:
 * - `update_plan`: Inline checklist tracking with revision bumping + `.harness/plans/` persistence.
 * - `use_skill`: On-demand Progressive Skill Disclosure loader for `.harness/skills/`, `.agents/skills/`, `.claude/skills/`.
 * - `delegate_subagent`: Scoped subagent delegation with recursion depth guard (`MAX_SUBAGENT_DEPTH`).
 * - `ask_user`: Crisp interactive clarification pause when facing ambiguity or choices.
 * - `memory_save` / `memory_search` / `memory_forget`: Deduplicated, searchable, prunable durable memory in `.harness/memory.md`.
 */
fun createHarnessMetaTools(
    workspaceDir: File,
    skillEngine: SkillEngine = SkillEngine(workspaceDir),
    customAgentRegistry: CustomAgentRegistry = CustomAgentRegistry(workspaceDir),
    subagentConfigResolver: (String?) -> LlmConfig? = { null },
    graphEngineProvider: () -> AgentGraphEngine
): List<AgentTool> {
    val json = Json { ignoreUnknownKeys = true }

    return listOf(
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "update_plan",
                description = "Create or update the live step-by-step checklist for multi-step work.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"goal":{"type":"string"},"steps":{"type":"array","items":{"type":"object","properties":{"id":{"type":"string"},"title":{"type":"string"},"status":{"type":"string","enum":["PENDING","IN_PROGRESS","COMPLETED","FAILED","SKIPPED"]}}}}},"required":["steps"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                    ?: return ToolResult(false, "", "Invalid JSON arguments for update_plan")
                val goal = obj["goal"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Current Task"
                val stepsArr = obj["steps"]?.jsonArray
                    ?: return ToolResult(false, "", "Missing required 'steps' array")

                val steps = stepsArr.mapIndexedNotNull { idx, elem ->
                    when (elem) {
                        is JsonPrimitive -> PlanStep(id = "s${idx + 1}", title = elem.content, status = PlanStepStatus.PENDING)
                        is JsonObject -> {
                            val title = elem["title"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
                            val id = elem["id"]?.jsonPrimitive?.contentOrNull ?: "s${idx + 1}"
                            val statusRaw = elem["status"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "PENDING"
                            val status = runCatching { PlanStepStatus.valueOf(statusRaw) }.getOrDefault(PlanStepStatus.PENDING)
                            PlanStep(id = id, title = title, status = status)
                        }
                        else -> null
                    }
                }
                if (steps.isEmpty()) return ToolResult(false, "", "steps array must contain at least one step")

                val prevRev = runCatching {
                    graphEngineProvider().getLatestState(context.threadId)?.plan?.revision ?: 0
                }.getOrDefault(0)
                val nextRev = prevRev + 1

                val plan = ExecutionPlan(
                    goal = goal,
                    steps = steps,
                    revision = nextRev,
                    awaitingApproval = context.policy.planGateActive,
                    autoAdvance = false
                )

                // Persist readable plan artifact to `.harness/plans/<threadId>.md`
                runCatching {
                    val plansDir = File(workspaceDir, ".harness/plans").apply { mkdirs() }
                    val safeTid = context.threadId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48).ifBlank { "default" }
                    val md = buildString {
                        appendLine("# Plan (rev $nextRev): $goal")
                        appendLine()
                        steps.forEach { s ->
                            val mark = when (s.status) {
                                PlanStepStatus.COMPLETED -> "x"
                                PlanStepStatus.IN_PROGRESS -> "~"
                                PlanStepStatus.FAILED -> "!"
                                PlanStepStatus.SKIPPED -> "-"
                                PlanStepStatus.PENDING -> " "
                            }
                            appendLine("- [$mark] **${s.id}**: ${s.title}")
                        }
                    }
                    File(plansDir, "$safeTid.md").writeText(md, Charsets.UTF_8)
                }

                val summary = steps.joinToString("\n") { "- [${it.status.name}] ${it.title}" }
                return ToolResult(
                    success = true,
                    output = "Plan updated (rev $nextRev, ${steps.size} steps):\n$summary",
                    updatedPlan = plan
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "use_skill",
                description = "Progressive Skill Disclosure: load the full markdown instructions for a workspace skill (e.g. 'research', 'plan', 'grill-me', 'review', 'customize').",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"command":{"type":"string","description":"Skill command name without leading slash, e.g. 'research' or 'review'"}},"required":["command"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val cmd = args["command"].orEmpty().trim().removePrefix("/")
                if (cmd.isBlank()) {
                    val available = skillEngine.listSkills().filterNot { it.isRuntimeAction }.joinToString(", ") { "/${it.command}" }
                    return ToolResult(false, "", "Missing 'command'. Available skills: $available")
                }
                val skill = skillEngine.findByCommand(cmd)
                    ?: return ToolResult(
                        false,
                        "",
                        "Skill '/$cmd' not found. Available: ${skillEngine.listSkills().filterNot { it.isRuntimeAction }.joinToString(", ") { "/${it.command}" }}"
                    )
                if (skill.isRuntimeAction) {
                    return ToolResult(true, "Skill '/${skill.command}' is a UI/runtime action (${skill.description}).")
                }
                val scopeNotes = buildList {
                    if (skill.readOnly) add("read-only mode enforced (mutating edits require approval)")
                    if (skill.allowedTools.isNotEmpty()) add("allowed tools: ${skill.allowedTools.sorted().joinToString(", ")}")
                }.joinToString("; ")
                val scopeHeader = if (scopeNotes.isNotBlank()) "\n[SKILL SCOPE: $scopeNotes]" else ""
                return ToolResult(
                    success = true,
                    output = "[LOADED SKILL: /${skill.command} — ${skill.title} (${skill.filePath})]$scopeHeader\n${skill.instructions}",
                    loadedSkill = LoadedSkillScope(
                        command = skill.command,
                        title = skill.title,
                        readOnly = skill.readOnly,
                        allowedTools = skill.allowedTools
                    )
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "delegate_subagent",
                description = "Delegate a scoped research or coding subtask to an isolated specialist or custom subagent (.harness/agents/ or .claude/agents/) and receive its concise summary.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"agent":{"type":"string","description":"Optional custom subagent name from .harness/agents/ or .claude/agents/ (e.g. 'research-scout', 'code-reviewer')"},"role":{"type":"string","enum":["FILE_RAG","TERMINAL_CODE","BROWSER_RESEARCH","NOTES_MCP"]},"modelTier":{"type":"string","enum":["default","fast","reasoning"],"description":"Optional model routing hint"},"task":{"type":"string","description":"Clear self-contained subtask and what to return"}},"required":["task"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val task = args["task"].orEmpty().trim()
                if (task.isBlank()) return ToolResult(false, "", "Missing required 'task' argument")

                // Component 12: Enforce subagent recursion depth ceiling to prevent runaway recursive spawning
                val parentDepth = runCatching {
                    graphEngineProvider().getLatestState(context.threadId)?.subagentDepth ?: 0
                }.getOrDefault(0)
                if (parentDepth >= AgentGraphEngine.MAX_SUBAGENT_DEPTH) {
                    return ToolResult(
                        success = false,
                        output = "",
                        errorMessage = "Subagent recursion depth limit reached ($parentDepth/${AgentGraphEngine.MAX_SUBAGENT_DEPTH}).",
                        diagnosticHint = "Complete the subtask directly using your available tools instead of delegating further."
                    )
                }

                val customAgentName = args["agent"].orEmpty().trim()
                val customSpec = if (customAgentName.isNotBlank()) customAgentRegistry.findByName(customAgentName) else null

                val roleName = args["role"]?.uppercase()?.trim()
                val role = customSpec?.role
                    ?: SpecialistRole.entries.firstOrNull { it.name == roleName }
                    ?: SpecialistRole.FILE_RAG

                val modelHint = args["modelTier"]?.trim()?.takeIf { it.isNotBlank() && it != "default" }
                    ?: customSpec?.model?.takeIf { it.isNotBlank() && it != "default" }
                val overrideCfg = subagentConfigResolver(modelHint)

                val effectiveTask = if (customSpec != null && customSpec.systemPrompt.isNotBlank()) {
                    "[CUSTOM SUBAGENT: ${customSpec.name} (${customSpec.filePath})]\n${customSpec.systemPrompt}\n\nSubtask: $task"
                } else {
                    task
                }

                val childThread = "${context.threadId}_sub_${UUID.randomUUID().toString().take(6)}"
                // Inherit planGateActive, allowedToolNames, toggles, mode & domain guardrails from parent policy
                // so delegating to a subagent can never bypass `/plan` or read-only skill restrictions.
                val subPolicy = context.policy.copy(
                    executionStyle = ExecutionStyle.FAST,
                    planGateActive = context.policy.planGateActive,
                    allowedToolNames = context.policy.allowedToolNames,
                    maxSteps = minOf(6, context.policy.maxSteps),
                    recursionLimit = minOf(12, context.policy.recursionLimit)
                )

                val graphEngine = graphEngineProvider()
                val events = graphEngine.startRun(
                    threadId = childThread,
                    userPrompt = effectiveTask,
                    policy = subPolicy,
                    agentMode = AgentMode.SINGLE,
                    specialistRole = role,
                    llmConfigOverride = overrideCfg,
                    subagentDepth = parentDepth + 1
                ).toList()

                val approval = events.filterIsInstance<GraphStreamEvent.ApprovalRequired>().lastOrNull()
                val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
                val failed = events.filterIsInstance<GraphStreamEvent.RunFailed>().lastOrNull()
                val childState = completed?.state ?: failed?.state ?: graphEngine.getLatestState(childThread)
                val childUntrusted = childState?.untrustedTaint == true
                val childPrivate = childState?.privateDataTaint == true
                val childSnapshots = childState?.fileSnapshots.orEmpty()
                if (childSnapshots.isNotEmpty()) {
                    graphEngine.recordChildFileSnapshots(context.threadId, childSnapshots)
                }

                if (approval != null) {
                    return ToolResult(
                        success = false,
                        output = "",
                        errorMessage = "Subagent (${customSpec?.name ?: role.label}) paused for approval: ${approval.approval.reason}",
                        untrustedContent = childUntrusted,
                        containsPrivateData = childPrivate,
                        diagnosticHint = "Perform the gated action directly in the main thread so the user can approve it."
                    )
                }
                val tag = customSpec?.name ?: role.label
                val modelSuffix = overrideCfg?.modelName?.takeIf { it.isNotBlank() }?.let { " via $it" }.orEmpty()
                return if (completed != null) {
                    ToolResult(
                        success = true,
                        output = "[Subagent $tag$modelSuffix Result]\n${completed.state.finalAnswer.orEmpty().ifBlank { "Completed." }}",
                        untrustedContent = childUntrusted,
                        containsPrivateData = childPrivate
                    )
                } else {
                    ToolResult(
                        success = false,
                        output = "",
                        errorMessage = failed?.error ?: "Subagent produced no result",
                        untrustedContent = childUntrusted,
                        containsPrivateData = childPrivate
                    )
                }
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "ask_user",
                description = "Ask the user a concise clarifying question with optional quick-reply choices before proceeding.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"question":{"type":"string"},"options":{"type":"array","items":{"type":"string"}}},"required":["question"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                    ?: return ToolResult(false, "", "Invalid JSON arguments for ask_user")
                val question = obj["question"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (question.isBlank()) return ToolResult(false, "", "Missing required 'question'")
                val options = obj["options"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    .orEmpty()
                val pending = PendingUserQuestion(
                    questionId = "q-${UUID.randomUUID().toString().take(8)}",
                    question = question,
                    options = options
                )
                return ToolResult(
                    success = true,
                    output = question,
                    askedQuestion = pending
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "memory_save",
                description = "Save a durable preference, project convention, or fact into workspace .harness/memory.md (auto-deduplicated) or AGENTS.md so future turns remember it.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.WRITE_LOCAL,
                parametersSchemaJson = """{"type":"object","properties":{"entry":{"type":"string","description":"Concise bullet point to remember"},"category":{"type":"string","description":"Optional tag like 'pref', 'project', 'fact'"},"target":{"type":"string","enum":["memory","agents"],"description":"Save to .harness/memory.md (default) or AGENTS.md"}},"required":["entry"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val rawEntry = args["entry"].orEmpty().trim()
                if (rawEntry.isBlank()) return ToolResult(false, "", "Missing required 'entry'")
                val cat = args["category"]?.trim()?.lowercase()?.replace(Regex("[^a-z0-9_-]"), "").orEmpty()
                val targetFile = if (args["target"]?.lowercase() == "agents") {
                    File(workspaceDir, "AGENTS.md")
                } else {
                    File(workspaceDir, ".harness/memory.md").apply { parentFile?.mkdirs() }
                }
                val before = if (targetFile.exists()) targetFile.readText(Charsets.UTF_8) else ""
                val stripped = rawEntry.removePrefix("- ").trim()
                val tagged = if (cat.isNotBlank() && !stripped.startsWith("[$cat]")) "[$cat] $stripped" else stripped
                val bullet = "- $tagged"

                // Auto-deduplicate exact or near-identical bullets (cosine >= 0.88)
                val existingLines = before.lines()
                val newVec = LocalEmbedder.embed(stripped)
                val alreadyExists = existingLines.any { line ->
                    val norm = line.trim().removePrefix("- ").trim()
                    if (norm.isEmpty() || norm.startsWith("#")) false
                    else norm.equals(tagged, ignoreCase = true) ||
                        norm.equals(stripped, ignoreCase = true) ||
                        LocalEmbedder.cosineSimilarity(newVec, LocalEmbedder.embed(norm)) >= 0.88
                }
                if (alreadyExists) {
                    return ToolResult(
                        success = true,
                        output = "Memory already present in ${targetFile.name} (skipped duplicate): $bullet"
                    )
                }

                val after = if (before.isBlank()) "# Harness Memory\n\n$bullet\n" else "${before.trimEnd()}\n$bullet\n"
                targetFile.writeText(after, Charsets.UTF_8)
                val diff = UnifiedDiffGenerator.diff(targetFile.name, before, after)
                return ToolResult(
                    success = true,
                    output = "Saved memory to ${targetFile.name}: $bullet",
                    diffPreview = diff.takeIf { it.isNotBlank() }
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "memory_search",
                description = "Search workspace persistent memory (.harness/memory.md and AGENTS.md) by keywords and semantic relevance.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string","description":"Topic or keywords to search in saved memory"},"topK":{"type":"integer","description":"Max matching entries (default 8)"}},"required":["query"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val query = args["query"].orEmpty().trim()
                if (query.isBlank()) return ToolResult(false, "", "Missing required 'query'")
                val topK = args["topK"]?.toIntOrNull()?.coerceIn(1, 25) ?: 8

                val entries = mutableListOf<Pair<String, String>>()
                listOf(
                    "memory.md" to File(workspaceDir, ".harness/memory.md"),
                    "AGENTS.md" to File(workspaceDir, "AGENTS.md")
                ).forEach { (label, file) ->
                    if (file.exists() && file.isFile) {
                        runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && !it.startsWith("#") }
                            .forEach { entries.add(label to it) }
                    }
                }
                if (entries.isEmpty()) {
                    return ToolResult(true, "No saved memories found in .harness/memory.md or AGENTS.md.")
                }

                val qLower = query.lowercase()
                val qVec = LocalEmbedder.embed(query)
                val scored = entries.map { (src, line) ->
                    val kw = if (line.lowercase().contains(qLower)) 0.65 else 0.0
                    val sem = LocalEmbedder.cosineSimilarity(qVec, LocalEmbedder.embed(line))
                    Triple(src, line, kw + sem)
                }
                    .filter { it.third >= 0.15 }
                    .sortedByDescending { it.third }
                    .take(topK)

                if (scored.isEmpty()) {
                    return ToolResult(true, "No memory entries matched '$query'.")
                }
                val out = scored.joinToString("\n") { (src, line, score) ->
                    "[$src | ${"%.2f".format(score)}] $line"
                }
                return ToolResult(true, out)
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "memory_forget",
                description = "Remove stale or unwanted memory entries matching a query from .harness/memory.md.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.WRITE_LOCAL,
                parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string","description":"Substring of the memory entry to remove"}},"required":["query"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val query = args["query"].orEmpty().trim()
                if (query.isBlank()) return ToolResult(false, "", "Missing required 'query'")
                val memFile = File(workspaceDir, ".harness/memory.md")
                if (!memFile.exists()) return ToolResult(true, "No .harness/memory.md file exists yet.")

                val before = memFile.readText(Charsets.UTF_8)
                val lines = before.lines()
                val removed = mutableListOf<String>()
                val kept = lines.filter { line ->
                    val trim = line.trim()
                    if (trim.isNotEmpty() && !trim.startsWith("#") && trim.contains(query, ignoreCase = true)) {
                        removed.add(trim)
                        false
                    } else true
                }
                if (removed.isEmpty()) {
                    return ToolResult(true, "No memory entries matched '$query'; nothing removed.")
                }
                val after = kept.joinToString("\n").trimEnd() + "\n"
                memFile.writeText(after, Charsets.UTF_8)
                val diff = UnifiedDiffGenerator.diff(memFile.name, before, after)
                return ToolResult(
                    success = true,
                    output = "Removed ${removed.size} memory entry(ies):\n" + removed.joinToString("\n"),
                    diffPreview = diff.takeIf { it.isNotBlank() }
                )
            }
        }
    )
}
