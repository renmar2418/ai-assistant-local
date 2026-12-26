package com.localagent.app.core.guardrails

import com.localagent.app.core.model.ToolCallRequest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class HarnessHookRule(
    val id: String = "rule",
    val type: String = "rule", // Phase 1: "rule" (forward-compatible for Phase 2 "command" / "http")
    val toolPattern: String = "*",
    val argContainsRegex: String = "",
    val action: String = "require_approval", // "allow" | "require_approval" | "deny"
    val message: String = "Hook triggered"
)

@Serializable
data class PostToolHookRule(
    val id: String = "audit",
    val type: String = "audit_log",
    val toolPattern: String = "*",
    val logFile: String = ".harness/hook_audit.log"
)

@Serializable
data class HarnessHooksConfig(
    val version: Int = 1,
    val preToolUse: List<HarnessHookRule> = emptyList(),
    val postToolUse: List<PostToolHookRule> = emptyList()
)

sealed class PreHookVerdict {
    data object Pass : PreHookVerdict()
    data class Deny(val ruleId: String, val reason: String) : PreHookVerdict()
    data class RequireApproval(val ruleId: String, val reason: String) : PreHookVerdict()
}

/**
 * Deterministic Lifecycle Hook Engine (`.harness/hooks.json`, inspired by Claude Code & Antigravity).
 * Evaluates pre-tool safety rules outside LLM discretion and records post-tool audit entries.
 */
class HookEngine(private val workspaceDir: File?) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    val hooksFile: File? = workspaceDir?.let { File(it, ".harness/hooks.json") }

    init {
        seedDefaultHooksIfMissing()
    }

    fun seedDefaultHooksIfMissing() {
        val f = hooksFile ?: return
        runCatching {
            if (!f.exists()) {
                f.parentFile?.mkdirs()
                val defaults = HarnessHooksConfig(
                    version = 1,
                    preToolUse = listOf(
                        HarnessHookRule(
                            id = "block-root-wipe",
                            type = "rule",
                            toolPattern = "terminal_*|termux_*",
                            argContainsRegex = "(?i)rm\\s+-rf\\s+/([\\s\"'\\*]|$)|mkfs\\.|dd\\s+if=",
                            action = "deny",
                            message = "Blocked destructive system wipe pattern via .harness/hooks.json"
                        )
                    ),
                    postToolUse = listOf(
                        PostToolHookRule(
                            id = "mutation-audit",
                            type = "audit_log",
                            toolPattern = "file_write|file_edit|file_delete|terminal_*|termux_*",
                            logFile = ".harness/hook_audit.log"
                        )
                    )
                )
                f.writeText(json.encodeToString(defaults) + "\n", Charsets.UTF_8)
            }
        }
    }

    fun loadConfig(): HarnessHooksConfig {
        val f = hooksFile ?: return HarnessHooksConfig()
        if (!f.exists()) return HarnessHooksConfig()
        return runCatching {
            json.decodeFromString<HarnessHooksConfig>(f.readText(Charsets.UTF_8))
        }.getOrDefault(HarnessHooksConfig())
    }

    fun evaluatePreToolUse(toolCall: ToolCallRequest): PreHookVerdict {
        val cfg = loadConfig()
        for (rule in cfg.preToolUse) {
            if (!matchesToolPattern(toolCall.name, rule.toolPattern)) continue
            if (rule.argContainsRegex.isNotBlank()) {
                val matched = runCatching {
                    Regex(rule.argContainsRegex).containsMatchIn(toolCall.argumentsJson)
                }.getOrDefault(false)
                if (!matched) continue
            }
            return when (rule.action.lowercase()) {
                "deny", "block" -> PreHookVerdict.Deny(rule.id, rule.message)
                "require_approval", "gate", "ask" -> PreHookVerdict.RequireApproval(rule.id, rule.message)
                else -> PreHookVerdict.Pass
            }
        }
        return PreHookVerdict.Pass
    }

    fun recordPostToolUse(toolCall: ToolCallRequest, success: Boolean, summary: String) {
        val ws = workspaceDir ?: return
        val cfg = loadConfig()
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        for (rule in cfg.postToolUse) {
            if (!matchesToolPattern(toolCall.name, rule.toolPattern)) continue
            if (rule.type.equals("audit_log", ignoreCase = true) && rule.logFile.isNotBlank()) {
                runCatching {
                    val logFile = File(ws, rule.logFile)
                    logFile.parentFile?.mkdirs()
                    val status = if (success) "OK" else "ERR"
                    val cleanSummary = summary.replace('\n', ' ').take(160)
                    logFile.appendText("[$ts] [$status] ${toolCall.name} args=${toolCall.argumentsJson.take(120)} -> $cleanSummary\n", Charsets.UTF_8)
                }
            }
        }
    }

    companion object {
        fun matchesToolPattern(toolName: String, pattern: String): Boolean {
            val trimmed = pattern.trim()
            if (trimmed.isEmpty() || trimmed == "*") return true
            return trimmed.split('|').any { token ->
                val p = token.trim()
                when {
                    p == "*" -> true
                    p.endsWith("*") -> toolName.startsWith(p.dropLast(1), ignoreCase = true)
                    else -> toolName.equals(p, ignoreCase = true)
                }
            }
        }
    }
}
