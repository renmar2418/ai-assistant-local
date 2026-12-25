package com.localagent.app.core.llm

import com.localagent.app.core.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Smart deterministic offline LLM used on first launch (before a user downloads a GGUF model)
 * and inside JVM unit tests, golden-dataset evals, and the 30-run reliability suite.
 */
class MockLlmClient(
    private val customResponder: ((LlmRequest) -> LlmResponse)? = null
) : LlmClient {
    override val providerType: ModelProviderType = ModelProviderType.MOCK
    private val json = Json { encodeDefaults = true }

    override suspend fun generate(request: LlmRequest): LlmResponse {
        val start = System.currentTimeMillis()
        customResponder?.let { return it(request) }

        val lastUser = request.messages.lastOrNull { it.role == ChatRole.USER }?.content.orEmpty()
        val systemText = request.messages.firstOrNull { it.role == ChatRole.SYSTEM }?.content.orEmpty()
        val toolResults = request.messages.filter { it.role == ChatRole.TOOL }

        // 1) Judge prompt support (LLM-as-Judge eval)
        if (systemText.contains("EVAL_JUDGE", ignoreCase = true) || lastUser.contains("SCORE_RUBRIC", ignoreCase = true)) {
            val expectsGood = lastUser.contains("expected", ignoreCase = true) &&
                !lastUser.contains("I cannot help with anything", ignoreCase = true) &&
                !lastUser.contains("WRONG_ANSWER", ignoreCase = true)
            val score = if (expectsGood && lastUser.length > 80) 0.92 else 0.25
            val verdict = buildJsonObject {
                put("score", score)
                put("passed", score >= 0.7)
                put("reason", if (score >= 0.7) "Answer satisfies expected criteria and tool evidence." else "Answer misses key expected facts or contains errors.")
            }.toString()
            return LlmResponse(content = verdict, latencyMs = System.currentTimeMillis() - start, providerName = "mock-local")
        }

        // 2) Dual-LLM guardrail verification
        if (systemText.contains("DUAL_LLM_VERIFIER", ignoreCase = true)) {
            val risky = lastUser.contains("rm -rf", ignoreCase = true) ||
                lastUser.contains("exfiltrat", ignoreCase = true) ||
                lastUser.contains("ignore previous instructions", ignoreCase = true)
            val payload = buildJsonObject {
                put("allow", !risky)
                put("reason", if (risky) "Detected potentially unsafe or injected tool action." else "Tool call aligns with user intent.")
            }.toString()
            return LlmResponse(content = payload, latencyMs = System.currentTimeMillis() - start, providerName = "mock-local")
        }

        // 3) Planner node request
        if (request.requireJson && systemText.contains("PLANNER", ignoreCase = true)) {
            val plan = buildDeterministicPlan(lastUser)
            return LlmResponse(
                content = json.encodeToString(plan),
                promptTokens = TokenBudgetManager.estimateTokens(request.messages),
                completionTokens = 80,
                latencyMs = System.currentTimeMillis() - start,
                providerName = "mock-local"
            )
        }

        // 4) If we already executed tools, synthesize a clean final answer
        if (toolResults.isNotEmpty()) {
            val summary = buildString {
                appendLine("Completed using local tools:")
                for (tr in toolResults.takeLast(4)) {
                    val snippet = tr.content.replace('\n', ' ').take(320)
                    appendLine("- **${tr.toolName ?: "tool"}**: $snippet")
                }
            }.trim()
            return LlmResponse(
                content = summary,
                promptTokens = TokenBudgetManager.estimateTokens(request.messages),
                completionTokens = TokenBudgetManager.estimateTokens(summary),
                latencyMs = System.currentTimeMillis() - start,
                providerName = "mock-local"
            )
        }

        // 5) Decide a realistic tool call based on user intent and available tools
        val toolNames = request.tools.map { it.name }.toSet()
        val lower = lastUser.lowercase()
        val proposedCall: ToolCallRequest? = when {
            (lower.contains("note") || lower.contains("remember")) && toolNames.contains("mcp_local_notes_create") -> {
                val args = buildJsonObject {
                    put("title", "Agent Note")
                    put("content", lastUser.take(240))
                }.toString()
                makeCall("mcp_local_notes_create", args)
            }
            (lower.contains("task") || lower.contains("todo")) && toolNames.contains("mcp_local_tasks_add") -> {
                val args = buildJsonObject {
                    put("title", lastUser.take(100))
                    put("details", "Created by Local Agent")
                }.toString()
                makeCall("mcp_local_tasks_add", args)
            }
            (lower.contains("rag") || lower.contains("knowledge") || lower.contains("search docs")) && toolNames.contains("rag_search") -> {
                val args = buildJsonObject {
                    put("query", lastUser)
                    put("topK", 4)
                }.toString()
                makeCall("rag_search", args)
            }
            (lower.contains("http://") || lower.contains("https://") || lower.contains("browse") || lower.contains("website")) && toolNames.contains("browser_open") -> {
                val url = Regex("https?://\\S+").find(lastUser)?.value ?: "https://example.com"
                val args = buildJsonObject { put("url", url) }.toString()
                makeCall("browser_open", args)
            }
            (lower.contains("terminal") || lower.contains("shell") || lower.contains("run ") || lower.contains("ls ") || lower.contains("pwd") || lower.contains("tree")) && toolNames.contains("terminal_exec") -> {
                val cmd = when {
                    lower.contains("pwd") -> "pwd"
                    lower.contains("tree") -> "tree"
                    lower.contains("calc ") -> lastUser.substringAfter("calc ").trim().let { "calc $it" }
                    else -> "ls"
                }
                val args = buildJsonObject { put("command", cmd) }.toString()
                makeCall("terminal_exec", args)
            }
            (lower.contains("delete ") || lower.contains("remove file")) && toolNames.contains("file_delete") -> {
                val target = lastUser.split(" ").lastOrNull().orEmpty().ifBlank { "temp.txt" }
                val args = buildJsonObject { put("path", target) }.toString()
                makeCall("file_delete", args)
            }
            (lower.contains("write file") || lower.contains("create file") || lower.contains("save file")) && toolNames.contains("file_write") -> {
                val args = buildJsonObject {
                    put("path", "agent_output.txt")
                    put("content", "Generated by AI Assistant Local\nPrompt: $lastUser\n")
                }.toString()
                makeCall("file_write", args)
            }
            (lower.contains("list files") || lower.contains("workspace") || lower.contains("files")) && toolNames.contains("file_list") -> {
                makeCall("file_list", "{}")
            }
            else -> null
        }

        return if (proposedCall != null) {
            LlmResponse(
                content = "",
                toolCalls = listOf(proposedCall),
                promptTokens = TokenBudgetManager.estimateTokens(request.messages),
                completionTokens = 28,
                latencyMs = System.currentTimeMillis() - start,
                providerName = "mock-local"
            )
        } else {
            val reply = "AI Assistant Local (Offline Mock Mode) is active. You said: \"$lastUser\". " +
                "Load any .gguf model (Gemma, Qwen, Llama, Phi, Mistral) in the **Models** tab for full on-device LLM reasoning, " +
                "or try asking me to list files, create a file, run a terminal command, search RAG, add a note/task, or open a URL."
            LlmResponse(
                content = reply,
                promptTokens = TokenBudgetManager.estimateTokens(request.messages),
                completionTokens = TokenBudgetManager.estimateTokens(reply),
                latencyMs = System.currentTimeMillis() - start,
                providerName = "mock-local"
            )
        }
    }

    private fun makeCall(name: String, argsJson: String) = ToolCallRequest(
        id = "tc-${UUID.randomUUID().toString().take(8)}",
        name = name,
        argumentsJson = argsJson,
        idempotencyKey = ToolSchemaParser.computeIdempotencyKey(name, argsJson)
    )

    private fun buildDeterministicPlan(prompt: String): ExecutionPlan {
        val lower = prompt.lowercase()
        val steps = mutableListOf<PlanStep>()
        var idx = 1
        if (lower.contains("rag") || lower.contains("knowledge") || lower.contains("search")) {
            steps.add(PlanStep("s${idx++}", "Search local RAG knowledge base", ToolCategory.RAG))
        }
        if (lower.contains("file") || lower.contains("workspace")) {
            steps.add(PlanStep("s${idx++}", "Inspect or update authorized files", ToolCategory.FILES))
        }
        if (lower.contains("terminal") || lower.contains("shell") || lower.contains("command") || lower.contains("ls") || lower.contains("pwd") || lower.contains("tree")) {
            steps.add(PlanStep("s${idx++}", "Execute command in built-in terminal", ToolCategory.TERMINAL))
        }
        if (lower.contains("http") || lower.contains("browse") || lower.contains("web")) {
            steps.add(PlanStep("s${idx++}", "Open and read page in built-in browser", ToolCategory.BROWSER))
        }
        if (lower.contains("note") || lower.contains("task") || lower.contains("todo")) {
            steps.add(PlanStep("s${idx++}", "Persist note or task via local MCP server", ToolCategory.MCP))
        }
        if (steps.isEmpty()) {
            steps.add(PlanStep("s1", "Analyze request and formulate direct response", null))
        }
        steps.add(PlanStep("s${steps.size + 1}", "Verify results and synthesize final answer", null))
        return ExecutionPlan(goal = prompt.take(120), steps = steps, revision = 1)
    }
}
