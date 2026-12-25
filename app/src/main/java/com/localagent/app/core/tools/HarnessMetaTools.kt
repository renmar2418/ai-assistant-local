package com.localagent.app.core.tools

import com.localagent.app.core.graph.AgentGraphEngine
import com.localagent.app.core.model.*
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/**
 * Harness Meta-Tools that turn a raw chatbot into a true agentic harness:
 * - `update_plan`: Inline checklist tracking without an extra KV-thrashing upfront LLM call.
 * - `delegate_subagent`: On-demand scoped subagent delegation with isolated context window.
 * - `ask_user`: Crisp interactive clarification pause when facing ambiguity or choices.
 * - `memory_save`: Persist durable workspace instructions/facts into `.harness/memory.md` (loaded automatically).
 */
fun createHarnessMetaTools(
    workspaceDir: File,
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

                val plan = ExecutionPlan(goal = goal, steps = steps, revision = 1)
                val summary = steps.joinToString("\n") { "- [${it.status.name}] ${it.title}" }
                return ToolResult(
                    success = true,
                    output = "Plan updated (${steps.size} steps):\n$summary",
                    updatedPlan = plan
                )
            }
        },

        object : AgentTool {
            override val definition = ToolDefinition(
                name = "delegate_subagent",
                description = "Delegate a scoped research or coding subtask to an isolated specialist subagent and receive its concise summary.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"role":{"type":"string","enum":["FILE_RAG","TERMINAL_CODE","BROWSER_RESEARCH","NOTES_MCP"]},"task":{"type":"string","description":"Clear self-contained subtask and what to return"}},"required":["task"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val task = args["task"].orEmpty().trim()
                if (task.isBlank()) return ToolResult(false, "", "Missing required 'task' argument")

                val roleName = args["role"]?.uppercase()?.trim()
                val role = SpecialistRole.entries.firstOrNull { it.name == roleName } ?: SpecialistRole.FILE_RAG
                val childThread = "${context.threadId}_sub_${UUID.randomUUID().toString().take(6)}"
                val subPolicy = context.policy.copy(
                    executionStyle = ExecutionStyle.FAST,
                    maxSteps = minOf(6, context.policy.maxSteps),
                    recursionLimit = minOf(12, context.policy.recursionLimit)
                )

                val events = graphEngineProvider().startRun(
                    threadId = childThread,
                    userPrompt = task,
                    policy = subPolicy,
                    agentMode = AgentMode.SINGLE,
                    specialistRole = role
                ).toList()

                val approval = events.filterIsInstance<GraphStreamEvent.ApprovalRequired>().lastOrNull()
                if (approval != null) {
                    return ToolResult(
                        success = false,
                        output = "",
                        errorMessage = "Subagent (${role.label}) paused for approval: ${approval.approval.reason}",
                        diagnosticHint = "Perform the gated action directly in the main thread so the user can approve it."
                    )
                }
                val completed = events.filterIsInstance<GraphStreamEvent.RunCompleted>().lastOrNull()
                val failed = events.filterIsInstance<GraphStreamEvent.RunFailed>().lastOrNull()
                return if (completed != null) {
                    ToolResult(
                        success = true,
                        output = "[Subagent ${role.label} Result]\n${completed.state.finalAnswer.orEmpty().ifBlank { "Completed." }}"
                    )
                } else {
                    ToolResult(
                        success = false,
                        output = "",
                        errorMessage = failed?.error ?: "Subagent produced no result"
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
                description = "Save a durable preference, project convention, or fact into workspace .harness/memory.md so future turns remember it.",
                category = ToolCategory.HARNESS,
                riskLevel = ToolRiskLevel.WRITE_LOCAL,
                parametersSchemaJson = """{"type":"object","properties":{"entry":{"type":"string","description":"Concise bullet point to remember"},"target":{"type":"string","enum":["memory","agents"],"description":"Save to .harness/memory.md (default) or AGENTS.md"}},"required":["entry"]}"""
            )

            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val entry = args["entry"].orEmpty().trim()
                if (entry.isBlank()) return ToolResult(false, "", "Missing required 'entry'")
                val targetFile = if (args["target"]?.lowercase() == "agents") {
                    File(workspaceDir, "AGENTS.md")
                } else {
                    File(workspaceDir, ".harness/memory.md").apply { parentFile?.mkdirs() }
                }
                val before = if (targetFile.exists()) targetFile.readText(Charsets.UTF_8) else ""
                val bullet = if (entry.startsWith("- ")) entry else "- $entry"
                val after = if (before.isBlank()) "# Harness Memory\n\n$bullet\n" else "${before.trimEnd()}\n$bullet\n"
                targetFile.writeText(after, Charsets.UTF_8)
                val diff = UnifiedDiffGenerator.diff(targetFile.name, before, after)
                return ToolResult(
                    success = true,
                    output = "Saved memory to ${targetFile.name}: $bullet",
                    diffPreview = diff
                )
            }
        }
    )
}
