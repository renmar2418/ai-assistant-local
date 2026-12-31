package com.pocket.app.core.tools

import com.pocket.app.core.graph.AgentGraphEngine
import com.pocket.app.core.llm.LlmConfig
import com.pocket.app.core.llm.LocalEmbedder
import com.pocket.app.core.model.*
import com.pocket.app.core.multiagent.WorktreeSandboxManager
import com.pocket.app.core.runtime.CustomScheduleManager
import com.pocket.app.core.skills.CustomAgentRegistry
import com.pocket.app.core.skills.SkillEngine
import com.pocket.app.core.skills.UnifiedRulesAndMemoryEngine
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/**
 * Harness Meta-Tools that turn a raw chatbot into a true Claude Code + Google Antigravity harness:
 * - `update_plan` / `update_focus`: Inline checklist tracking & live present-participle status pill.
 * - `use_skill`: On-demand Progressive Skill Disclosure loader for `.harness/skills/`, `.agents/skills/`, `.claude/skills/`.
 * - `define_subagent` / `delegate_subagent` (with `workspace="inherit|branch|share"`) / `send_message`: Full subagent lifecycle & isolated worktrees.
 * - `ask_user` / `ask_question`: Interactive clarification with single/multi-select (`is_multi_select`) and multi-question stepper.
 * - `schedule_task`: One-shot countdown timers & recurring prompt crons enforced under `SANDBOXED` read-only policy.
 * - `memory_save` / `memory_search` / `memory_forget`: Cross-worktree Auto-Memory (`.harness/memory.md` + topic files).
 */
fun createHarnessMetaTools(
    workspaceDir: File,
    skillEngine: SkillEngine = SkillEngine(workspaceDir),
    customAgentRegistry: CustomAgentRegistry = CustomAgentRegistry(workspaceDir),
    subagentConfigResolver: (String?) -> LlmConfig? = { null },
    customThemeManager: com.pocket.app.core.theme.CustomThemeManager? = null,
    onThemeCreated: ((com.pocket.app.core.theme.CustomThemePreset) -> Unit)? = null,
    worktreeManager: WorktreeSandboxManager = WorktreeSandboxManager(workspaceDir),
    scheduleManager: CustomScheduleManager = CustomScheduleManager(workspaceDir),
    worktreeEngineBuilder: ((File) -> AgentGraphEngine)? = null,
    onWorktreeRecorded: (String, SubagentWorktreeRecord) -> Unit = { _, _ -> },
    onScheduleCreated: () -> Unit = {},
    toolRegistryProvider: (() -> ToolRegistry)? = null,
    graphEngineProvider: () -> AgentGraphEngine
): List<AgentTool> {
    val json = Json { ignoreUnknownKeys = true }

    fun parseQuestionPayload(argumentsJson: String): Result<PendingUserQuestion> = runCatching {
        val obj = json.parseToJsonElement(argumentsJson).jsonObject
        val items = mutableListOf<PendingQuestionItem>()
        obj["questions"]?.jsonArray?.forEach { elem ->
            val qObj = runCatching { elem.jsonObject }.getOrNull() ?: return@forEach
            val qText = qObj["question"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (qText.isBlank()) return@forEach
            val opts = qObj["options"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            val multi = qObj["is_multi_select"]?.jsonPrimitive?.booleanOrNull
                ?: qObj["isMultiSelect"]?.jsonPrimitive?.booleanOrNull
                ?: false
            items.add(PendingQuestionItem(question = qText, options = opts, isMultiSelect = multi))
        }

        if (items.isNotEmpty()) {
            val first = items.first()
            PendingUserQuestion(
                questionId = "q-${UUID.randomUUID().toString().take(8)}",
                question = first.question,
                options = first.options,
                isMultiSelect = first.isMultiSelect,
                questions = items
            )
        } else {
            val question = obj["question"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            require(question.isNotBlank()) { "Missing required 'question' or 'questions'" }
            val options = obj["options"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            val isMulti = obj["is_multi_select"]?.jsonPrimitive?.booleanOrNull
                ?: obj["isMultiSelect"]?.jsonPrimitive?.booleanOrNull
                ?: false
            PendingUserQuestion(
                questionId = "q-${UUID.randomUUID().toString().take(8)}",
                question = question,
                options = options,
                isMultiSelect = isMulti,
                questions = listOf(PendingQuestionItem(question = question, options = options, isMultiSelect = isMulti))
            )
        }
    }

    val askSchema = """{"type":"object","properties":{"question":{"type":"string","description":"Question text (or use 'questions' array for multiple)"},"options":{"type":"array","items":{"type":"string"},"description":"Options list — put '(Recommended) ...' first"},"is_multi_select":{"type":"boolean","description":"Allow selecting multiple checkboxes"},"questions":{"type":"array","items":{"type":"object","properties":{"question":{"type":"string"},"options":{"type":"array","items":{"type":"string"}},"is_multi_select":{"type":"boolean"}},"required":["question","options"]}}}}"""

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
                            val status = runCatching {
                                when (statusRaw) {
                                    "DONE" -> PlanStepStatus.COMPLETED
                                    else -> PlanStepStatus.valueOf(statusRaw)
                                }
                            }.getOrDefault(PlanStepStatus.PENDING)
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

                runCatching {
                    val plansDir = com.pocket.app.core.storage.PocketPaths.forWorkspace(workspaceDir).plansDir.apply { mkdirs() }
                    val safeTid = com.pocket.app.core.storage.PocketPaths.safeSlug(context.threadId, fallback = "default", maxLen = 48)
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
                name = "update_focus",
                description = "Update the live status summary pill shown in Chat while multi-step tools run (concise 3-8 word present-participle phrase, e.g. 'Inspecting auth token refresh flow').",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"focus":{"type":"string","description":"Concise present-participle phrase describing current high-level activity"}},"required":["focus"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val focus = parseArgs(argumentsJson)["focus"].orEmpty().trim().take(90)
                if (focus.isBlank()) return ToolResult(false, "", "Missing 'focus' phrase")
                return ToolResult(
                    success = true,
                    output = "Updated live focus: $focus",
                    updatedFocus = focus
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
                name = "define_subagent",
                description = "Define a reusable custom subagent in .harness/agents/<name>.md that can then be invoked repeatedly via delegate_subagent.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.WRITE_LOCAL,
                parametersSchemaJson = """{"type":"object","properties":{"name":{"type":"string","description":"Unique slug name, e.g. 'test-runner'"},"description":{"type":"string","description":"When and how this subagent should be used"},"systemPrompt":{"type":"string","description":"Full system prompt instructions for the subagent"},"role":{"type":"string","enum":["FILE_RAG","TERMINAL_CODE","BROWSER_RESEARCH","NOTES_MCP"]},"model":{"type":"string","description":"Optional model tier ('default', 'fast', 'reasoning') or model ID"},"enableWriteTools":{"type":"boolean","description":"Allow file/shell mutations (default true)"},"allowedTools":{"type":"array","items":{"type":"string"}}},"required":["name","description","systemPrompt"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                    ?: return ToolResult(false, "", "Invalid JSON arguments for define_subagent")
                val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sys = obj["systemPrompt"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val roleRaw = obj["role"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val role = SpecialistRole.entries.firstOrNull { it.name.equals(roleRaw, ignoreCase = true) }
                    ?: SpecialistRole.FILE_RAG
                val model = obj["model"]?.jsonPrimitive?.contentOrNull?.ifBlank { "default" } ?: "default"
                val enableWrite = obj["enableWriteTools"]?.jsonPrimitive?.booleanOrNull ?: true
                val allowed = obj["allowedTools"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    ?.toSet()
                    .orEmpty()

                return customAgentRegistry.defineAgent(
                    name = name,
                    description = desc,
                    systemPrompt = sys,
                    role = role,
                    model = model,
                    enableWriteTools = enableWrite,
                    allowedTools = allowed
                ).fold(
                    onSuccess = { spec ->
                        ToolResult(true, "Defined custom subagent `${spec.name}` (${spec.filePath}). Invoke via `delegate_subagent(agent=\"${spec.name}\", task=\"...\")`.")
                    },
                    onFailure = { err ->
                        ToolResult(false, "", err.message ?: "Failed to define subagent")
                    }
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "delegate_subagent",
                description = "Delegate a scoped research or coding subtask to an isolated specialist or custom subagent (.harness/agents/, .agents/agents/, .claude/agents/) with optional isolated 'branch'/'share' worktree sandbox.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"agent":{"type":"string","description":"Optional custom subagent name (e.g. 'research-scout', 'code-reviewer')"},"role":{"type":"string","enum":["FILE_RAG","TERMINAL_CODE","BROWSER_RESEARCH","NOTES_MCP"]},"model":{"type":"string","description":"Optional exact model name or handle"},"modelTier":{"type":"string","enum":["default","fast","reasoning"]},"workspace":{"type":"string","enum":["inherit","branch","share"],"description":"Workspace isolation mode: 'inherit' (default) or isolated 'branch'/'share' worktree copy"},"task":{"type":"string","description":"Clear self-contained subtask and what to return"}},"required":["task"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val task = args["task"].orEmpty().trim()
                if (task.isBlank()) return ToolResult(false, "", "Missing required 'task' argument")

                val parentEngine = graphEngineProvider()
                val parentDepth = runCatching {
                    parentEngine.getLatestState(context.threadId)?.subagentDepth ?: 0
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

                val modelHint = args["model"]?.trim()?.takeIf { it.isNotBlank() && !it.equals("default", ignoreCase = true) }
                    ?: args["modelTier"]?.trim()?.takeIf { it.isNotBlank() && !it.equals("default", ignoreCase = true) }
                    ?: customSpec?.model?.takeIf { it.isNotBlank() && !it.equals("default", ignoreCase = true) }
                val overrideCfg = subagentConfigResolver(modelHint)

                val workspaceMode = args["workspace"]?.trim()?.lowercase()?.takeIf { it in setOf("inherit", "branch", "share") }
                    ?: "inherit"
                val childThread = "${context.threadId}_sub_${UUID.randomUUID().toString().take(6)}"
                val tag = customSpec?.name ?: role.label

                var worktreeSetup: Pair<File, SubagentWorktreeRecord>? = null
                val targetEngine = if (workspaceMode in setOf("branch", "share") && worktreeEngineBuilder != null) {
                    val created = worktreeManager.createWorktree(tag, childThread, workspaceMode)
                    worktreeSetup = created
                    worktreeEngineBuilder(created.first)
                } else {
                    parentEngine
                }

                val effectiveTask = buildString {
                    if (customSpec != null && customSpec.systemPrompt.isNotBlank()) {
                        appendLine("[CUSTOM SUBAGENT: ${customSpec.name} (${customSpec.filePath})]")
                        appendLine(customSpec.systemPrompt)
                        appendLine()
                    }
                    if (worktreeSetup != null) {
                        appendLine("[ISOLATED WORKTREE (${workspaceMode.uppercase()}): Your workspace is an isolated copy (`${worktreeSetup.second.relativeDir}`). Edit files freely inside this worktree; the parent user can review your diff and merge into the main workspace.]")
                        appendLine()
                    }
                    append("Subtask: $task")
                }

                val mergedAllowedTools = when {
                    context.policy.allowedToolNames.isNotEmpty() && customSpec?.allowedTools?.isNotEmpty() == true ->
                        context.policy.allowedToolNames.intersect(customSpec.allowedTools)
                    customSpec?.allowedTools?.isNotEmpty() == true -> customSpec.allowedTools
                    else -> context.policy.allowedToolNames
                }
                val readOnlyEnforced = context.policy.readOnlySkillActive || (customSpec?.enableWriteTools == false)
                val subPolicy = context.policy.copy(
                    executionStyle = ExecutionStyle.FAST,
                    planGateActive = context.policy.planGateActive,
                    readOnlySkillActive = readOnlyEnforced,
                    allowedToolNames = mergedAllowedTools,
                    toolAllowlistEnforced = mergedAllowedTools.isNotEmpty(),
                    maxSteps = minOf(6, context.policy.maxSteps),
                    recursionLimit = minOf(12, context.policy.recursionLimit)
                )

                val events = targetEngine.startRun(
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
                val childState = completed?.state ?: failed?.state ?: targetEngine.getLatestState(childThread)
                val childUntrusted = childState?.untrustedTaint == true
                val childPrivate = childState?.privateDataTaint == true

                if (worktreeSetup == null) {
                    val childSnapshots = childState?.fileSnapshots.orEmpty()
                    if (childSnapshots.isNotEmpty()) {
                        parentEngine.recordChildFileSnapshots(context.threadId, childSnapshots)
                    }
                } else {
                    val finalizedWt = worktreeManager.finalizeRecord(
                        worktreeSetup.second,
                        summary = completed?.state?.finalAnswer.orEmpty().ifBlank { task }
                    )
                    onWorktreeRecorded(context.threadId, finalizedWt)
                }

                if (approval != null) {
                    return ToolResult(
                        success = false,
                        output = "",
                        errorMessage = "Subagent ($tag, conversationId=$childThread) paused for approval: ${approval.approval.reason}",
                        untrustedContent = childUntrusted,
                        containsPrivateData = childPrivate,
                        diagnosticHint = "Perform the gated action directly in the main thread so the user can approve it."
                    )
                }
                val modelSuffix = overrideCfg?.modelName?.takeIf { it.isNotBlank() }?.let { " via $it" }.orEmpty()
                val wtNote = worktreeSetup?.second?.let { wt ->
                    val (modFiles, _) = worktreeManager.inspectChanges(wt.worktreeId)
                    "\n[Worktree `${wt.worktreeId}` ($workspaceMode): ${modFiles.size} file(s) modified — review/merge in Auxiliary Pane]"
                }.orEmpty()
                return if (completed != null) {
                    ToolResult(
                        success = true,
                        output = "[Subagent $tag$modelSuffix | conversationId=$childThread]$wtNote\n${completed.state.finalAnswer.orEmpty().ifBlank { "Completed." }}",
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
                name = "send_message",
                description = "Send a follow-up task or message to an existing subagent using its conversationId (returned by delegate_subagent) so it continues with full prior context.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"recipient":{"type":"string","description":"Subagent conversationId returned by delegate_subagent"},"message":{"type":"string","description":"Follow-up instruction or question for that subagent"}},"required":["recipient","message"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val recipient = args["recipient"].orEmpty().trim()
                val msg = args["message"].orEmpty().trim()
                if (recipient.isBlank() || msg.isBlank()) {
                    return ToolResult(false, "", "Both 'recipient' (subagent conversationId) and 'message' are required.")
                }
                val ge = graphEngineProvider()
                val prev = ge.getLatestState(recipient)
                    ?: return ToolResult(false, "", "Subagent conversation '$recipient' not found.")
                if (prev.subagentDepth >= AgentGraphEngine.MAX_SUBAGENT_DEPTH + 1) {
                    return ToolResult(false, "", "Subagent recursion depth exceeded.")
                }
                val subPolicy = context.policy.copy(
                    executionStyle = ExecutionStyle.FAST,
                    planGateActive = context.policy.planGateActive,
                    allowedToolNames = context.policy.allowedToolNames,
                    maxSteps = minOf(6, context.policy.maxSteps),
                    recursionLimit = minOf(12, context.policy.recursionLimit)
                )
                val role = prev.activeSpecialistRole?.let { rName ->
                    SpecialistRole.entries.firstOrNull { it.name == rName }
                } ?: SpecialistRole.FILE_RAG

                val events = ge.startRun(
                    threadId = recipient,
                    userPrompt = msg,
                    policy = subPolicy,
                    agentMode = AgentMode.SINGLE,
                    specialistRole = role,
                    existingMessages = prev.messages.filter { it.role != ChatRole.SYSTEM },
                    llmConfigOverride = prev.activeLlmConfigOverride,
                    subagentDepth = prev.subagentDepth.coerceAtLeast(1)
                ).toList()

                val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
                val failed = events.filterIsInstance<GraphStreamEvent.RunFailed>().lastOrNull()
                return if (completed != null) {
                    ToolResult(
                        success = true,
                        output = "[Subagent Reply ($recipient)]\n${completed.state.finalAnswer.orEmpty().ifBlank { "Completed." }}",
                        untrustedContent = completed.state.untrustedTaint,
                        containsPrivateData = completed.state.privateDataTaint
                    )
                } else {
                    ToolResult(false, "", failed?.error ?: "Subagent '$recipient' did not complete.")
                }
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "schedule_task",
                description = "Schedule a one-shot countdown timer (durationSeconds) or recurring background task (intervalMinutes or cronExpression) enforced under SANDBOXED read-only guardrails.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.WRITE_LOCAL,
                parametersSchemaJson = """{"type":"object","properties":{"prompt":{"type":"string","description":"Prompt or notification message when triggered"},"title":{"type":"string","description":"Short schedule label"},"durationSeconds":{"type":"integer","description":"One-shot timer delay in seconds"},"intervalMinutes":{"type":"integer","description":"Recurring interval in minutes"},"cronExpression":{"type":"string","description":"Optional 5-field cron expression (e.g. '0 9 * * *')"}},"required":["prompt"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                    ?: return ToolResult(false, "", "Invalid JSON arguments for schedule_task")
                val prompt = obj["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (prompt.isBlank()) return ToolResult(false, "", "Missing 'prompt' for schedule_task")
                val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val dur = obj["durationSeconds"]?.jsonPrimitive?.longOrNull ?: 0L
                val interval = obj["intervalMinutes"]?.jsonPrimitive?.longOrNull ?: 0L
                val cron = obj["cronExpression"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val created = scheduleManager.addSchedule(
                    prompt = prompt,
                    title = title,
                    durationSeconds = dur,
                    intervalMinutes = interval,
                    cronExpression = cron
                )
                onScheduleCreated()
                return ToolResult(
                    success = true,
                    output = "Scheduled `${created.title}` (${created.scheduleSpec}, id=${created.id}) under SANDBOXED read-only background policy."
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "swarm_post",
                description = "Post a concise status update, finding, or handoff message onto the current conversation's shared /swarm board.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"sender":{"type":"string","description":"Worker name (e.g. 'researcher-1', 'reviewer')"},"role":{"type":"string","description":"Short role label"},"content":{"type":"string","description":"Message to post on the shared swarm board"},"status":{"type":"string","enum":["WORKING","WAITING","DONE","BLOCKED"]}},"required":["sender","content"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val sender = args["sender"].orEmpty().trim().ifBlank { "worker" }
                val role = args["role"].orEmpty().trim().ifBlank { "Swarm Worker" }
                val content = args["content"].orEmpty().trim()
                val status = args["status"].orEmpty().trim().uppercase().ifBlank { "DONE" }
                if (content.isBlank()) return ToolResult(false, "", "Missing 'content' for swarm_post")
                val ge = graphEngineProvider()
                val cur = ge.getLatestState(context.threadId)
                if (cur != null) {
                    val msg = SwarmBoardMessage(
                        id = "sw-${UUID.randomUUID().toString().take(8)}",
                        sender = sender,
                        role = role,
                        modelLabel = cur.lastRuntimeInfo?.displayLabel().orEmpty(),
                        content = content.take(1200),
                        status = status
                    )
                    ge.saveExternalState(cur.copy(swarmBoard = (cur.swarmBoard + msg).takeLast(60)))
                }
                return ToolResult(true, "Posted to /swarm board as @$sender ($status).")
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "create_theme",
                description = "Create and save a custom Antigravity color & wallpaper theme preset in .harness/themes/<id>.json and activate it.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.WRITE_LOCAL,
                parametersSchemaJson = """{"type":"object","properties":{"id":{"type":"string","description":"Short slug id (e.g. 'ocean_dusk')"},"name":{"type":"string","description":"Display name"},"description":{"type":"string"},"darkPrimaryHex":{"type":"string","description":"Accent hex for dark mode (e.g. '#38BDF8')"},"lightPrimaryHex":{"type":"string","description":"Accent hex for light mode (e.g. '#0284C7')"},"darkCodeBgHex":{"type":"string"},"lightCodeBgHex":{"type":"string"},"wallpaperGradientStartHex":{"type":"string"},"wallpaperGradientEndHex":{"type":"string"}},"required":["name","darkPrimaryHex"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val mgr = customThemeManager
                    ?: return ToolResult(false, "", "Custom theme manager is unavailable.")
                val args = parseArgs(argumentsJson)
                val name = args["name"].orEmpty().trim()
                val darkPrimary = args["darkPrimaryHex"].orEmpty().trim()
                if (name.isBlank() || darkPrimary.isBlank()) {
                    return ToolResult(false, "", "Both 'name' and 'darkPrimaryHex' are required.")
                }
                val preset = com.pocket.app.core.theme.CustomThemePreset(
                    id = args["id"].orEmpty().trim().ifBlank { name },
                    name = name,
                    description = args["description"].orEmpty().trim(),
                    darkPrimaryHex = darkPrimary,
                    lightPrimaryHex = args["lightPrimaryHex"].orEmpty().trim().ifBlank { darkPrimary },
                    darkCodeBgHex = args["darkCodeBgHex"].orEmpty().trim().ifBlank { "#0C0C0B" },
                    lightCodeBgHex = args["lightCodeBgHex"].orEmpty().trim().ifBlank { "#F1EFE9" },
                    wallpaperGradientStartHex = args["wallpaperGradientStartHex"].orEmpty().trim(),
                    wallpaperGradientEndHex = args["wallpaperGradientEndHex"].orEmpty().trim()
                )
                return mgr.saveCustomTheme(preset).fold(
                    onSuccess = { saved ->
                        onThemeCreated?.invoke(saved)
                        ToolResult(true, "Saved and activated custom theme '${saved.name}' (.harness/themes/${saved.id}.json).")
                    },
                    onFailure = { err ->
                        ToolResult(false, "", err.message ?: "Failed to save theme")
                    }
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "ask_user",
                description = "Ask the user one or more clarifying questions with single-select or multi-select (`is_multi_select: true`) choices before proceeding.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = askSchema
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult =
                parseQuestionPayload(argumentsJson).fold(
                    onSuccess = { pending -> ToolResult(success = true, output = pending.question, askedQuestion = pending) },
                    onFailure = { err -> ToolResult(false, "", err.message ?: "Invalid ask_user payload") }
                )
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "ask_question",
                description = "Antigravity alias for ask_user: ask one or more single- or multi-select (`is_multi_select: true`) questions.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = askSchema
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult =
                parseQuestionPayload(argumentsJson).fold(
                    onSuccess = { pending -> ToolResult(success = true, output = pending.question, askedQuestion = pending) },
                    onFailure = { err -> ToolResult(false, "", err.message ?: "Invalid ask_question payload") }
                )
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "memory_save",
                description = "Save a durable preference, convention, or fact into cross-worktree Auto-Memory (.harness/memory.md or .harness/memory/<topic>.md), CLAUDE.local.md, or AGENTS.md.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.WRITE_LOCAL,
                parametersSchemaJson = """{"type":"object","properties":{"entry":{"type":"string","description":"Concise bullet point to remember"},"category":{"type":"string","description":"Optional tag like 'pref', 'project', 'fact'"},"topic":{"type":"string","description":"Optional topic slug saving into .harness/memory/<topic>.md"},"target":{"type":"string","enum":["memory","agents","claude"],"description":"Save to Auto-Memory (default), AGENTS.md, or CLAUDE.local.md"}},"required":["entry"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val rawEntry = args["entry"].orEmpty().trim()
                if (rawEntry.isBlank()) return ToolResult(false, "", "Missing required 'entry'")
                val cat = args["category"].orEmpty()
                val topic = args["topic"].orEmpty()
                val target = args["target"]?.lowercase() ?: "memory"
                val (_, msg) = UnifiedRulesAndMemoryEngine.saveAutoMemoryNote(
                    workspaceDir = workspaceDir,
                    entry = rawEntry,
                    target = target,
                    topic = topic,
                    category = cat
                )
                return ToolResult(success = true, output = msg)
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "memory_search",
                description = "Search workspace Auto-Memory (.harness/memory.md, .harness/memory/*.md) and rule files (AGENTS.md, CLAUDE.md, GEMINI.md) by keyword and semantic relevance.",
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
                entries.addAll(UnifiedRulesAndMemoryEngine.loadAllMemoryBullets(workspaceDir))
                listOf("AGENTS.md", "CLAUDE.md", "CLAUDE.local.md", "GEMINI.md").forEach { name ->
                    val f = File(workspaceDir, name)
                    if (f.exists() && f.isFile) {
                        runCatching { f.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && !it.startsWith("#") }
                            .forEach { entries.add(name to it) }
                    }
                }
                if (entries.isEmpty()) {
                    return ToolResult(true, "No saved memories found.")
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
                description = "Remove stale or unwanted memory entries matching a query from .harness/memory.md and topic memory files.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.WRITE_LOCAL,
                parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string","description":"Substring of the memory entry to remove"}},"required":["query"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val query = args["query"].orEmpty().trim()
                if (query.isBlank()) return ToolResult(false, "", "Missing required 'query'")
                val harnessDir = UnifiedRulesAndMemoryEngine.resolveSharedHarnessDir(workspaceDir)
                val targets = buildList {
                    add(File(harnessDir, "memory.md"))
                    File(harnessDir, "memory").listFiles { f ->
                        f.isFile && f.extension.equals("md", ignoreCase = true) && !f.name.equals("MEMORY.md", ignoreCase = true)
                    }?.forEach { add(it) }
                }.filter { it.exists() }
                if (targets.isEmpty()) return ToolResult(true, "No Auto-Memory files exist yet.")

                val removed = mutableListOf<String>()
                for (memFile in targets) {
                    val before = memFile.readText(Charsets.UTF_8)
                    val fileRemoved = mutableListOf<String>()
                    val kept = before.lines().filter { line ->
                        val trim = line.trim()
                        if (trim.isNotEmpty() && !trim.startsWith("#") && trim.contains(query, ignoreCase = true)) {
                            fileRemoved.add(trim)
                            false
                        } else true
                    }
                    if (fileRemoved.isNotEmpty()) {
                        removed.addAll(fileRemoved)
                        memFile.writeText(kept.joinToString("\n").trimEnd() + "\n", Charsets.UTF_8)
                    }
                }
                if (removed.isEmpty()) {
                    return ToolResult(true, "No memory entries matched '$query'; nothing removed.")
                }
                return ToolResult(
                    success = true,
                    output = "Removed ${removed.size} memory entry(ies):\n" + removed.joinToString("\n")
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "tool_search",
                description = "Search deferred tools (GitHub, Browser, MCP, Android, RAG, Shizuku, etc.) by keyword or capability and unlock their full schemas for the next step.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string","description":"Capability or tool name keywords, e.g. 'github pull request' or 'mcp note'"},"limit":{"type":"integer","description":"Max tools to unlock (1-10, default 6)"}},"required":["query"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                    ?: return ToolResult(false, "", "Invalid JSON arguments for tool_search")
                val query = obj["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (query.isBlank()) return ToolResult(false, "", "Missing required 'query'")
                val limit = obj["limit"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 10) ?: 6

                val registry = toolRegistryProvider?.invoke()
                    ?: return ToolResult(true, "Tool registry lookup is unavailable in this sandbox; use currently attached tools.")

                val enabled = registry.listDefinitions(context.policy)
                    .filterNot { it.name == "tool_search" }
                    .filter { def ->
                        !context.policy.toolAllowlistEnforced || def.name in context.policy.allowedToolNames
                    }

                val qLower = query.lowercase()
                val qTokens = qLower.split(Regex("[^a-z0-9_]+")).filter { it.length >= 2 }
                val qVec = LocalEmbedder.embed(query)

                val scored = enabled.map { def ->
                    val haystack = "${def.name} ${def.name.replace('_', ' ')} ${def.category.label} ${def.description}".lowercase()
                    var score = 0.0
                    if (haystack.contains(qLower)) score += 1.0
                    qTokens.forEach { tok -> if (haystack.contains(tok)) score += 0.35 }
                    score += LocalEmbedder.cosineSimilarity(qVec, LocalEmbedder.embed(haystack))
                    def to score
                }
                    .filter { it.second >= 0.20 }
                    .sortedByDescending { it.second }
                    .take(limit)

                if (scored.isEmpty()) {
                    return ToolResult(true, "No enabled tools matched '$query'.")
                }

                val unlocked = scored.map { it.first.name }.toSet()
                val out = buildString {
                    appendLine("Unlocked ${scored.size} tool(s) for immediate use in subsequent turns:")
                    scored.forEach { (def, _) ->
                        appendLine("- `${def.name}` [${def.category.label} / ${def.riskLevel.name}]: ${def.description}")
                        appendLine("  Schema: ${def.parametersSchemaJson}")
                    }
                }.trimEnd()

                return ToolResult(
                    success = true,
                    output = out,
                    unlockedTools = unlocked
                )
            }
        }
    )
}
