package com.localagent.app.core.guardrails

import com.localagent.app.core.model.ExecutionPlan
import com.localagent.app.core.model.PlanStepStatus
import com.localagent.app.core.model.ToolCallRequest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
    val action: String = "require_approval", // "allow" | "require_approval" | "deny"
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
data class HarnessHooksConfig(
    val version: Int = 2,
    val preToolUse: List<HarnessHookRule> = emptyList(),
    val postToolUse: List<PostToolHookRule> = emptyList(),
    val onStop: List<OnStopHookRule> = emptyList()
)

sealed class PreHookVerdict {
    data object Pass : PreHookVerdict()
    data class Deny(val ruleId: String, val reason: String) : PreHookVerdict()
    data class RequireApproval(val ruleId: String, val reason: String) : PreHookVerdict()
}

data class HookValidationIssue(
    val ruleId: String,
    val message: String
)

/**
 * Deterministic Lifecycle Hook Engine (`.harness/hooks.json`, inspired by Claude Code & Antigravity).
 * Evaluates PreToolUse safety rules, PostToolUse audit & syntax validators, and OnStop verification checks
 * strictly outside LLM discretion.
 */
class HookEngine(private val workspaceDir: File?) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    val hooksFile: File? = workspaceDir?.let { File(it, ".harness/hooks.json") }

    private data class CachedHooks(
        val lastModified: Long,
        val length: Long,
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
        runCatching {
            if (!f.exists()) {
                f.parentFile?.mkdirs()
                val defaults = HarnessHooksConfig(
                    version = 2,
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
                    )
                )
                f.writeText(json.encodeToString(defaults) + "\n", Charsets.UTF_8)
            }
        }
    }

    fun loadConfig(): HarnessHooksConfig {
        val f = hooksFile ?: return HarnessHooksConfig()
        if (!f.exists()) {
            synchronized(cacheLock) { cachedHooks = null }
            return HarnessHooksConfig()
        }
        val mod = f.lastModified()
        val len = f.length()
        val hit = cachedHooks
        if (hit != null && hit.lastModified == mod && hit.length == len) {
            return hit.config
        }
        val parsed = runCatching {
            json.decodeFromString<HarnessHooksConfig>(f.readText(Charsets.UTF_8))
        }.getOrDefault(HarnessHooksConfig())
        synchronized(cacheLock) {
            cachedHooks = CachedHooks(mod, len, parsed)
        }
        return parsed
    }

    /**
     * Evaluates all matching PreToolUse rules with strict deny-wins precedence:
     * any `deny`/`block` overrides `ask` and `allow`; any `require_approval`/`gate`/`ask` overrides `allow`.
     * Tool arguments are recursively JSON-decoded before regex matching so JSON escapes (`\/`, `\u002f`)
     * cannot bypass hook patterns.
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
                "require_approval", "gate", "ask" -> {
                    if (pendingAsk == null) {
                        pendingAsk = PreHookVerdict.RequireApproval(rule.id, rule.message)
                    }
                }
                else -> Unit // "allow" / "pass": continue evaluating so later deny/ask rules still win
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

    private fun extractDecodedArgStrings(argumentsJson: String): List<String> {
        val out = LinkedHashSet<String>()
        out.add(argumentsJson)
        val elem = runCatching { json.parseToJsonElement(argumentsJson) }.getOrNull()
        if (elem != null) {
            val collected = mutableListOf<String>()
            collectJsonStrings(elem, collected)
            collected.forEach { raw ->
                out.add(raw)
                // Normalized whitespace/command view so multi-space or newline tricks still match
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

    fun recordPostToolUse(toolCall: ToolCallRequest, success: Boolean, summary: String) {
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
                    val cleanSummary = summary.replace('\n', ' ').take(160)
                    logFile.appendText("[$ts] [$status] ${toolCall.name} args=${toolCall.argumentsJson.take(120)} -> $cleanSummary\n", Charsets.UTF_8)
                }
            }
        }
    }

    /**
     * Deterministic PostToolUse validator: immediately validates syntax of edited `.json` and `.xml`
     * files right after `file_write` / `file_edit` so broken edits are caught before continuing.
     */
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

    /**
     * Deterministic OnStop verification hook: runs before the agent declares `COMPLETED`
     * to verify modified files and optional plan-completion constraints.
     */
    fun evaluateOnStop(
        editedPaths: List<String>,
        plan: ExecutionPlan?
    ): List<HookValidationIssue> {
        val ws = workspaceDir ?: return emptyList()
        val cfg = loadConfig()
        val rules = cfg.onStop.ifEmpty {
            listOf(OnStopHookRule(id = "default-syntax-check", type = "validate_edited_files"))
        }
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

        /**
         * Deterministic syntax validator for common structured workspace files (JSON, XML).
         * Returns null if valid or unsupported extension; returns a concrete error message if broken.
         */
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
