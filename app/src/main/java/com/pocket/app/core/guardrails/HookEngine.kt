package com.pocket.app.core.guardrails

import com.pocket.app.core.model.ExecutionPlan
import com.pocket.app.core.model.PlanStepStatus
import com.pocket.app.core.model.ToolCallRequest
import com.pocket.app.core.storage.PocketPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

@Serializable
data class HarnessHookRule(
    val id: String = "rule",
    val type: String = "rule",
    val toolPattern: String = "*",
    val argContainsRegex: String = "",
    val action: String = "require_approval", // "allow" | "require_approval" | "soft_deny" | "deny"
    val message: String = "Hook triggered"
)

@Serializable
data class PostToolHookRule(
    val id: String = "audit",
    val type: String = "audit_log", // "audit_log" | "validate_syntax"
    val toolPattern: String = "*",
    val logFile: String = ".harness/hook_audit.log",
    val message: String = "Post-tool validation failed"
)

@Serializable
data class OnStopHookRule(
    val id: String = "verify-before-stop",
    val type: String = "validate_edited_files", // "validate_edited_files" | "check_plan"
    val message: String = "Pre-completion verification failed"
)

@Serializable
data class LifecycleContextHookRule(
    val id: String = "lifecycle-note",
    val injectContext: String = "",
    val logFile: String = ""
)

@Serializable
data class UserPromptHookRule(
    val id: String = "prompt-filter",
    val promptContainsRegex: String = "",
    val action: String = "allow", // "allow" | "deny" | "inject_context"
    val message: String = "",
    val injectContext: String = ""
)

@Serializable
data class OutputRedactionHookRule(
    val id: String = "redact-secrets",
    val toolPattern: String = "*",
    val patternRegex: String = "",
    val replacement: String = "[REDACTED_BY_HOOK]"
)

@Serializable
data class HarnessHooksConfig(
    val version: Int = 3,
    val sessionStart: List<LifecycleContextHookRule> = emptyList(),
    val userPromptSubmit: List<UserPromptHookRule> = emptyList(),
    val preToolUse: List<HarnessHookRule> = emptyList(),
    val postToolUse: List<PostToolHookRule> = emptyList(),
    val preCompact: List<LifecycleContextHookRule> = emptyList(),
    val subagentStop: List<OnStopHookRule> = emptyList(),
    val onStop: List<OnStopHookRule> = emptyList(),
    val outputRedaction: List<OutputRedactionHookRule> = emptyList()
)

sealed class PreHookVerdict {
    data object Pass : PreHookVerdict()
    data class Deny(val ruleId: String, val reason: String) : PreHookVerdict()
    data class RequireApproval(val ruleId: String, val reason: String, val isSoftDeny: Boolean = false) : PreHookVerdict()
}

sealed class UserPromptHookVerdict {
    data class Allowed(val injectedContext: String = "") : UserPromptHookVerdict()
    data class Blocked(val ruleId: String, val reason: String) : UserPromptHookVerdict()
}

data class HookValidationIssue(
    val ruleId: String,
    val message: String
)

/**
 * v1.4.14 Pillar 5 — Deterministic Lifecycle Hook Engine v3
 * Loads global `.pocket/config/hooks.json`, merged with workspace `.harness/hooks.json`
 * and `.claude/settings.json` compat rules.
 * Evaluates `SessionStart`, `UserPromptSubmit`, `PreToolUse` (with `soft_deny`), `PostToolUse`,
 * `PreCompact`, `SubagentStop`, `OnStop`, and deterministic `outputRedaction` strictly outside LLM discretion.
 * Respects `Restricted Mode` (`workspaceTrusted = false`): untrusted repo context-injection/audit hooks are blocked
 * while built-in safety `deny` guardrails always protect the device.
 */
class HookEngine(
    private val workspaceDir: File?,
    private val pocketPaths: PocketPaths? = workspaceDir?.let { PocketPaths.forWorkspace(it) }
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    val globalHooksFile: File? = pocketPaths?.hooksJsonFile
    val hooksFile: File? = globalHooksFile ?: workspaceDir?.let { File(it, ".harness/hooks.json") }
    val workspaceHooksFile: File? = workspaceDir?.let { File(it, ".harness/hooks.json") }
    val claudeSettingsFile: File? = workspaceDir?.let { File(it, ".claude/settings.json") }

    private data class CachedHooks(
        val signature: String,
        val config: HarnessHooksConfig
    )

    private val cacheLock = Any()
    @Volatile
    private var cachedHooks: CachedHooks? = null

    init {
        seedDefaultHooksIfMissing()
    }

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedHooks = null
        }
    }

    fun seedDefaultHooksIfMissing() {
        val f = hooksFile ?: return
        if (workspaceHooksFile?.exists() == true && !f.exists()) return
        runCatching {
            if (!f.exists()) {
                f.parentFile?.mkdirs()
                val defaults = HarnessHooksConfig(
                    version = 3,
                    preToolUse = listOf(
                        HarnessHookRule(
                            id = "block-root-wipe",
                            type = "rule",
                            toolPattern = "terminal_*|termux_*",
                            argContainsRegex = "(?i)rm\\s+-rf\\s+/([\\s\"'\\*]|$)|mkfs\\.|dd\\s+if=",
                            action = "deny",
                            message = "Blocked destructive system wipe pattern via .harness/hooks.json"
                        ),
                        HarnessHookRule(
                            id = "soft-deny-git-force",
                            type = "rule",
                            toolPattern = "terminal_*|termux_*",
                            argContainsRegex = "(?i)git\\s+(push\\s+--force|reset\\s+--hard|clean\\s+-fdx)",
                            action = "soft_deny",
                            message = "Soft-denied destructive git rewrite — explicit approval required"
                        )
                    ),
                    postToolUse = listOf(
                        PostToolHookRule(
                            id = "mutation-audit",
                            type = "audit_log",
                            toolPattern = "file_write|file_edit|file_delete|terminal_*|termux_*|code_exec",
                            logFile = ".harness/hook_audit.log"
                        ),
                        PostToolHookRule(
                            id = "validate-edited-syntax",
                            type = "validate_syntax",
                            toolPattern = "file_write|file_edit",
                            logFile = "",
                            message = "Syntax check failed on edited file"
                        )
                    ),
                    onStop = listOf(
                        OnStopHookRule(
                            id = "verify-edited-files",
                            type = "validate_edited_files",
                            message = "One or more edited JSON/XML files have syntax errors"
                        )
                    ),
                    outputRedaction = listOf(
                        OutputRedactionHookRule(
                            id = "redact-inline-api-keys",
                            toolPattern = "*",
                            patternRegex = "\\b(sk-ant-[A-Za-z0-9_-]{16,}|sk-or-v1-[A-Za-z0-9_-]{16,}|ghp_[A-Za-z0-9]{24,})\\b",
                            replacement = "[REDACTED_API_KEY]"
                        )
                    )
                )
                f.writeText(json.encodeToString(defaults) + "\n", Charsets.UTF_8)
            }
        }
    }

    fun loadConfig(): HarnessHooksConfig {
        val hf = hooksFile
        val whf = workspaceHooksFile?.takeIf { it.canonicalPath != hf?.canonicalPath }
        val cf = claudeSettingsFile
        val sig = buildString {
            append(hf?.takeIf { it.exists() }?.let { "${it.lastModified()}:${it.length()}" } ?: "no-hf")
            append('|')
            append(whf?.takeIf { it.exists() }?.let { "${it.lastModified()}:${it.length()}" } ?: "no-whf")
            append('|')
            append(cf?.takeIf { it.exists() }?.let { "${it.lastModified()}:${it.length()}" } ?: "no-cf")
        }
        val hit = cachedHooks
        if (hit != null && hit.signature == sig) {
            return hit.config
        }

        val globalCfg = if (hf != null && hf.exists()) {
            runCatching { json.decodeFromString<HarnessHooksConfig>(hf.readText(Charsets.UTF_8)) }
                .getOrDefault(HarnessHooksConfig())
        } else {
            HarnessHooksConfig()
        }
        val workspaceCfg = if (whf != null && whf.exists()) {
            runCatching { json.decodeFromString<HarnessHooksConfig>(whf.readText(Charsets.UTF_8)) }
                .getOrNull()
        } else {
            null
        }
        val baseCfg = if (workspaceCfg != null) {
            HarnessHooksConfig(
                version = maxOf(globalCfg.version, workspaceCfg.version),
                sessionStart = (globalCfg.sessionStart + workspaceCfg.sessionStart).distinctBy { it.id },
                userPromptSubmit = (globalCfg.userPromptSubmit + workspaceCfg.userPromptSubmit).distinctBy { it.id },
                preToolUse = (globalCfg.preToolUse + workspaceCfg.preToolUse).distinctBy { it.id },
                postToolUse = (globalCfg.postToolUse + workspaceCfg.postToolUse).distinctBy { it.id },
                preCompact = (globalCfg.preCompact + workspaceCfg.preCompact).distinctBy { it.id },
                subagentStop = (globalCfg.subagentStop + workspaceCfg.subagentStop).distinctBy { it.id },
                onStop = (globalCfg.onStop + workspaceCfg.onStop).distinctBy { it.id },
                outputRedaction = (globalCfg.outputRedaction + workspaceCfg.outputRedaction).distinctBy { it.id }
            )
        } else {
            globalCfg
        }
        val merged = mergeClaudeSettingsHooks(baseCfg, cf)
        synchronized(cacheLock) {
            cachedHooks = CachedHooks(sig, merged)
        }
        return merged
    }

    /**
     * Merges `.claude/settings.json` `permissions.deny` / `permissions.ask` / `hooks` rules seamlessly
     * into [HarnessHooksConfig] for Claude Code repository drop-in compatibility.
     */
    private fun mergeClaudeSettingsHooks(base: HarnessHooksConfig, claudeFile: File?): HarnessHooksConfig {
        if (claudeFile == null || !claudeFile.exists() || !claudeFile.isFile) return base
        val root = runCatching { json.parseToJsonElement(claudeFile.readText(Charsets.UTF_8)).jsonObject }.getOrNull()
            ?: return base
        val extraPre = mutableListOf<HarnessHookRule>()
        val perms = root["permissions"]?.jsonObject
        perms?.get("deny")?.jsonArray?.forEachIndexed { idx, elem ->
            val spec = elem.jsonPrimitive.contentOrNull?.trim().orEmpty()
            parseClaudePermissionSpec(spec, "claude-deny-$idx", "deny")?.let { extraPre.add(it) }
        }
        perms?.get("ask")?.jsonArray?.forEachIndexed { idx, elem ->
            val spec = elem.jsonPrimitive.contentOrNull?.trim().orEmpty()
            parseClaudePermissionSpec(spec, "claude-ask-$idx", "soft_deny")?.let { extraPre.add(it) }
        }
        return if (extraPre.isEmpty()) base else base.copy(preToolUse = base.preToolUse + extraPre)
    }

    private fun parseClaudePermissionSpec(spec: String, id: String, action: String): HarnessHookRule? {
        if (spec.isBlank()) return null
        val match = Regex("""^([A-Za-z_]+)(?:\((.+)\))?$""").matchEntire(spec) ?: return null
        val kind = match.groupValues[1].lowercase()
        val inner = match.groupValues[2].trim()
        val toolPat = when (kind) {
            "bash", "shell" -> "terminal_*|termux_*"
            "edit", "write" -> "file_write|file_edit|file_delete"
            "read" -> "file_read"
            "webfetch" -> "web_fetch|browser_*"
            else -> kind
        }
        val argRx = if (inner.isBlank() || inner == "*") "" else Regex.escape(inner.removeSuffix("*").trim())
        return HarnessHookRule(
            id = id,
            toolPattern = toolPat,
            argContainsRegex = argRx,
            action = action,
            message = "Matched `.claude/settings.json` rule `$spec`"
        )
    }

    fun evaluateSessionStart(workspaceTrusted: Boolean = true): String {
        if (!workspaceTrusted) return ""
        val cfg = loadConfig()
        if (cfg.sessionStart.isEmpty()) return ""
        return cfg.sessionStart.mapNotNull { it.injectContext.trim().takeIf { s -> s.isNotEmpty() } }
            .joinToString("\n")
    }

    fun evaluatePreCompact(workspaceTrusted: Boolean = true): String {
        if (!workspaceTrusted) return ""
        val cfg = loadConfig()
        if (cfg.preCompact.isEmpty()) return ""
        return cfg.preCompact.mapNotNull { it.injectContext.trim().takeIf { s -> s.isNotEmpty() } }
            .joinToString("\n")
    }

    fun evaluateUserPromptSubmit(userPrompt: String, workspaceTrusted: Boolean = true): UserPromptHookVerdict {
        if (!workspaceTrusted) return UserPromptHookVerdict.Allowed()
        val cfg = loadConfig()
        if (cfg.userPromptSubmit.isEmpty()) return UserPromptHookVerdict.Allowed()
        val injected = mutableListOf<String>()
        for (rule in cfg.userPromptSubmit) {
            if (rule.promptContainsRegex.isNotBlank()) {
                val rx = runCatching { Regex(rule.promptContainsRegex) }.getOrNull() ?: continue
                if (!rx.containsMatchIn(userPrompt)) continue
            }
            when (rule.action.lowercase().trim()) {
                "deny", "block" -> {
                    val reason = rule.message.ifBlank { "Blocked by UserPromptSubmit hook '${rule.id}'" }
                    GuardrailsEngine.recordSecurityEvent("HOOK_PROMPT_DENY", "user_prompt", reason)
                    return UserPromptHookVerdict.Blocked(rule.id, reason)
                }
                "inject_context", "allow" -> {
                    if (rule.injectContext.isNotBlank()) injected.add(rule.injectContext.trim())
                }
            }
        }
        return UserPromptHookVerdict.Allowed(injected.joinToString("\n"))
    }

    /**
     * Evaluates all matching PreToolUse rules with strict deny-wins precedence:
     * any `deny`/`block` overrides `soft_deny`/`ask` and `allow`; any `soft_deny`/`require_approval`/`gate`/`ask` overrides `allow`.
     */
    fun evaluatePreToolUse(toolCall: ToolCallRequest): PreHookVerdict {
        val cfg = loadConfig()
        if (cfg.preToolUse.isEmpty()) return PreHookVerdict.Pass

        val matchCandidates = extractDecodedArgStrings(toolCall.argumentsJson)
        var pendingAsk: PreHookVerdict.RequireApproval? = null

        for (rule in cfg.preToolUse) {
            if (!matchesToolPattern(toolCall.name, rule.toolPattern)) continue
            if (rule.argContainsRegex.isNotBlank()) {
                val regex = runCatching { Regex(rule.argContainsRegex) }.getOrNull() ?: continue
                val matched = matchCandidates.any { regex.containsMatchIn(it) }
                if (!matched) continue
            }
            when (rule.action.lowercase().trim()) {
                "deny", "block" -> {
                    GuardrailsEngine.recordSecurityEvent(
                        category = "HOOK_DENY",
                        toolName = toolCall.name,
                        summary = "PreToolUse hook '${rule.id}' denied: ${rule.message}"
                    )
                    return PreHookVerdict.Deny(rule.id, rule.message)
                }
                "soft_deny" -> {
                    if (pendingAsk == null) {
                        pendingAsk = PreHookVerdict.RequireApproval(
                            ruleId = rule.id,
                            reason = "[soft_deny] ${rule.message}",
                            isSoftDeny = true
                        )
                    }
                }
                "require_approval", "gate", "ask" -> {
                    if (pendingAsk == null) {
                        pendingAsk = PreHookVerdict.RequireApproval(rule.id, rule.message)
                    }
                }
                else -> Unit
            }
        }
        if (pendingAsk != null) {
            GuardrailsEngine.recordSecurityEvent(
                category = "HOOK_GATE",
                toolName = toolCall.name,
                summary = "PreToolUse hook '${pendingAsk.ruleId}' required approval: ${pendingAsk.reason}"
            )
            return pendingAsk
        }
        return PreHookVerdict.Pass
    }

    fun redactToolOutput(toolName: String, rawOutput: String): String {
        if (rawOutput.isEmpty()) return rawOutput
        val rules = loadConfig().outputRedaction
        if (rules.isEmpty()) return rawOutput
        var current = rawOutput
        for (rule in rules) {
            if (!matchesToolPattern(toolName, rule.toolPattern)) continue
            if (rule.patternRegex.isBlank()) continue
            val rx = runCatching { Regex(rule.patternRegex) }.getOrNull() ?: continue
            current = rx.replace(current, rule.replacement)
        }
        return current
    }

    private fun extractDecodedArgStrings(argumentsJson: String): List<String> {
        val out = LinkedHashSet<String>()
        out.add(argumentsJson)
        val elem = runCatching { json.parseToJsonElement(argumentsJson) }.getOrNull()
        if (elem != null) {
            val collected = mutableListOf<String>()
            collectJsonStrings(elem, collected)
            collected.forEach { raw ->
                out.add(raw)
                val normalized = raw.replace(Regex("[\\t\\r\\n]+"), " ").trim()
                if (normalized.isNotEmpty()) out.add(normalized)
            }
            if (collected.size > 1) {
                out.add(collected.joinToString("\n"))
            }
        }
        return out.toList()
    }

    private fun collectJsonStrings(elem: JsonElement, out: MutableList<String>) {
        when (elem) {
            is JsonPrimitive -> {
                val text = elem.contentOrNull ?: elem.content
                if (text.isNotEmpty()) out.add(text)
            }
            is JsonArray -> elem.forEach { collectJsonStrings(it, out) }
            is JsonObject -> elem.values.forEach { collectJsonStrings(it, out) }
        }
    }

    fun recordPostToolUse(toolCall: ToolCallRequest, success: Boolean, summary: String, workspaceTrusted: Boolean = true) {
        if (!workspaceTrusted) return
        val ws = workspaceDir ?: return
        val cfg = loadConfig()
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val wsCanon = runCatching { ws.canonicalFile }.getOrNull() ?: return
        for (rule in cfg.postToolUse) {
            if (!matchesToolPattern(toolCall.name, rule.toolPattern)) continue
            if (rule.type.equals("audit_log", ignoreCase = true) && rule.logFile.isNotBlank()) {
                runCatching {
                    val logFile = resolveSafeFile(ws, rule.logFile)
                    if (logFile == null || logFile.canonicalPath == wsCanon.canonicalPath || logFile.isDirectory) {
                        GuardrailsEngine.recordSecurityEvent(
                            category = "HOOK_LOG_BLOCKED",
                            toolName = toolCall.name,
                            summary = "Blocked PostToolUse hook '${rule.id}' logFile outside workspace: ${rule.logFile}"
                        )
                        return@runCatching
                    }
                    logFile.parentFile?.mkdirs()
                    val status = if (success) "OK" else "ERR"
                    val cleanSummary = redactToolOutput(toolCall.name, summary).replace('\n', ' ').take(160)
                    logFile.appendText("[$ts] [$status] ${toolCall.name} args=${toolCall.argumentsJson.take(120)} -> $cleanSummary\n", Charsets.UTF_8)
                }
            }
        }
    }

    fun evaluatePostToolValidation(toolCall: ToolCallRequest): List<HookValidationIssue> {
        val ws = workspaceDir ?: return emptyList()
        val cfg = loadConfig()
        val matchingValidators = cfg.postToolUse.filter {
            it.type.equals("validate_syntax", ignoreCase = true) && matchesToolPattern(toolCall.name, it.toolPattern)
        }
        if (matchingValidators.isEmpty()) return emptyList()

        val relPath = runCatching {
            json.parseToJsonElement(toolCall.argumentsJson).jsonObject["path"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return emptyList()

        val target = resolveSafeFile(ws, relPath) ?: return emptyList()
        val err = validateFileSyntax(target) ?: return emptyList()
        val ruleId = matchingValidators.first().id
        return listOf(HookValidationIssue(ruleId, "$relPath: $err"))
    }

    fun evaluateSubagentStop(editedPaths: List<String>): List<HookValidationIssue> {
        val ws = workspaceDir ?: return emptyList()
        val rules = loadConfig().subagentStop.ifEmpty {
            listOf(OnStopHookRule(id = "subagent-syntax-check", type = "validate_edited_files"))
        }
        return runStopRules(ws, rules, editedPaths, plan = null)
    }

    fun evaluateOnStop(
        editedPaths: List<String>,
        plan: ExecutionPlan?
    ): List<HookValidationIssue> {
        val ws = workspaceDir ?: return emptyList()
        val cfg = loadConfig()
        val rules = cfg.onStop.ifEmpty {
            listOf(OnStopHookRule(id = "default-syntax-check", type = "validate_edited_files"))
        }
        return runStopRules(ws, rules, editedPaths, plan)
    }

    private fun runStopRules(
        ws: File,
        rules: List<OnStopHookRule>,
        editedPaths: List<String>,
        plan: ExecutionPlan?
    ): List<HookValidationIssue> {
        val issues = mutableListOf<HookValidationIssue>()
        for (rule in rules) {
            when (rule.type.lowercase()) {
                "validate_edited_files" -> {
                    for (rel in editedPaths.distinct()) {
                        val file = resolveSafeFile(ws, rel) ?: continue
                        val err = validateFileSyntax(file)
                        if (err != null) {
                            issues.add(HookValidationIssue(rule.id, "$rel: $err"))
                        }
                    }
                }
                "check_plan" -> {
                    val incomplete = plan?.steps?.filter {
                        it.status == PlanStepStatus.PENDING || it.status == PlanStepStatus.IN_PROGRESS
                    }.orEmpty()
                    if (incomplete.isNotEmpty()) {
                        issues.add(
                            HookValidationIssue(
                                rule.id,
                                "Plan still has ${incomplete.size} unfinished step(s): ${incomplete.joinToString(", ") { it.title }}"
                            )
                        )
                    }
                }
            }
        }
        return issues
    }

    private fun resolveSafeFile(ws: File, path: String): File? {
        val candidate = if (File(path).isAbsolute) File(path).canonicalFile else File(ws, path).canonicalFile
        val wsCanon = ws.canonicalFile
        return if (candidate.path == wsCanon.path || candidate.path.startsWith(wsCanon.path + File.separator)) {
            candidate
        } else null
    }

    companion object {
        private val strictJson = Json { ignoreUnknownKeys = false }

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

        fun validateFileSyntax(file: File): String? {
            if (!file.exists() || !file.isFile || file.length() > 1_000_000L) return null
            val ext = file.extension.lowercase()
            return when (ext) {
                "json" -> {
                    val content = runCatching { file.readText(Charsets.UTF_8) }.getOrElse { return "Unable to read JSON: ${it.message}" }
                    if (content.isBlank()) return "JSON file is empty"
                    runCatching { strictJson.parseToJsonElement(content); null }
                        .getOrElse { "Invalid JSON syntax: ${it.message?.lines()?.firstOrNull()?.take(180)}" }
                }
                "xml" -> {
                    val content = runCatching { file.readText(Charsets.UTF_8) }.getOrElse { return "Unable to read XML: ${it.message}" }
                    if (content.isBlank()) return "XML file is empty"
                    runCatching {
                        val dbf = DocumentBuilderFactory.newInstance().apply {
                            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                        }
                        dbf.newDocumentBuilder().parse(content.byteInputStream(Charsets.UTF_8))
                        null
                    }.getOrElse { "Invalid XML syntax: ${it.message?.lines()?.firstOrNull()?.take(180)}" }
                }
                else -> null
            }
        }
    }
}
