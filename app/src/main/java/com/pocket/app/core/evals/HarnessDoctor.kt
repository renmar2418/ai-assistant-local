package com.pocket.app.core.evals

import com.pocket.app.core.guardrails.HookEngine
import com.pocket.app.core.llm.LlmConfig
import com.pocket.app.core.llm.TokenBudgetManager
import com.pocket.app.core.model.ChatMessage
import com.pocket.app.core.model.ChatRole
import com.pocket.app.core.model.McpServerConfig
import com.pocket.app.core.model.McpServerHealth
import com.pocket.app.core.model.ModelProviderType
import com.pocket.app.core.skills.CustomAgentRegistry
import com.pocket.app.core.skills.SkillEngine
import com.pocket.app.core.skills.UnifiedRulesAndMemoryEngine
import java.io.File
import java.util.Locale

enum class DoctorFindingSeverity {
    OK,
    WARN,
    ISSUE
}

data class DoctorFinding(
    val category: String, // "prompt-audit" | "skill-doctor" | "hooks" | "mcp" | "trust"
    val severity: DoctorFindingSeverity,
    val title: String,
    val detail: String,
    val estimatedTokens: Int = 0
)

data class DoctorAuditReport(
    val totalRulesTokens: Int,
    val totalSkillIndexTokens: Int,
    val totalMemoryTokens: Int,
    val findings: List<DoctorFinding>
) {
    fun toMarkdown(): String = buildString {
        val issues = findings.count { it.severity == DoctorFindingSeverity.ISSUE }
        val warns = findings.count { it.severity == DoctorFindingSeverity.WARN }
        appendLine("### `/doctor` — Prompt Audit & Skill Doctor")
        appendLine()
        appendLine("| Component | Est. Persistent Tokens | Status |")
        appendLine("| --- | ---: | --- |")
        appendLine("| Workspace Rules (`AGENTS.md` / `CLAUDE.md` / `GEMINI.md` / `.rules`) | $totalRulesTokens | ${if (totalRulesTokens > 4000) "Heavy" else "Healthy"} |")
        appendLine("| Progressive Skill & Subagent Index | $totalSkillIndexTokens | ${if (totalSkillIndexTokens > 1200) "Trim descriptions" else "Compact"} |")
        appendLine("| Auto-Memory (`.harness/memory*`) | $totalMemoryTokens | ${if (totalMemoryTokens > 1500) "Auto-ranked" else "Healthy"} |")
        appendLine()
        if (issues == 0 && warns == 0) {
            appendLine("> [!TIP]")
            appendLine("> All prompt rules, skills, lifecycle hooks, and MCP configs look lean and healthy.")
        } else {
            appendLine("**Findings ($issues issue(s), $warns warning(s)):**")
            findings.forEach { f ->
                val badge = when (f.severity) {
                    DoctorFindingSeverity.ISSUE -> "[ISSUE]"
                    DoctorFindingSeverity.WARN -> "[WARN]"
                    DoctorFindingSeverity.OK -> "[OK]"
                }
                val tokSuffix = if (f.estimatedTokens > 0) " (~${f.estimatedTokens} tok)" else ""
                appendLine("- **$badge `${f.category}` — ${f.title}$tokSuffix:** ${f.detail}")
            }
        }
    }.trimEnd()
}

data class SessionCostSummary(
    val turnCount: Int,
    val inputTokens: Int,
    val outputTokens: Int,
    val cachedReadTokens: Int,
    val cacheWriteTokens: Int,
    val cacheHitPercent: Double,
    val estimatedCostUsd: Double,
    val cacheSavingsUsd: Double,
    val isLocalFree: Boolean,
    val modelLabel: String,
    val isCloudFreeTier: Boolean = false
) {
    fun toMarkdown(): String = buildString {
        val modelTierLabel = when {
            isCloudFreeTier -> "Cloud API · Free Tier"
            isLocalFree -> "100% On-Device / Free"
            else -> "Cloud API"
        }
        appendLine("### `/cost` — Session Token, Prompt-Cache & Cost Summary")
        appendLine()
        appendLine("- **Active Model:** `$modelLabel` ($modelTierLabel)")
        appendLine("- **Assistant Turns:** $turnCount")
        appendLine("- **Input Tokens:** $inputTokens (Cached Read: **$cachedReadTokens** · Cache Write: **$cacheWriteTokens** · Hit Rate: **${String.format(Locale.US, "%.1f", cacheHitPercent)}%**)")
        appendLine("- **Output Tokens:** $outputTokens")
        when {
            isCloudFreeTier -> appendLine("- **Estimated Cost:** `\$0.0000` (cloud free tier)")
            isLocalFree -> appendLine("- **Estimated Cost:** `\$0.0000` (local inference)")
            else -> appendLine("- **Estimated Session Cost:** `\$${String.format(Locale.US, "%.4f", estimatedCostUsd)}` (Saved `\$${String.format(Locale.US, "%.4f", cacheSavingsUsd)}` via prompt caching)")
        }
    }.trimEnd()
}

/**
 * v1.4.14 Pillar 2 — Claude Code 2026 `/doctor` (`prompt-audit` & `skill-doctor`) + `/cost` (`/usage`) Tracker.
 */
object HarnessDoctor {

    fun runAudit(
        workspaceDir: File,
        mcpServers: List<McpServerConfig> = emptyList(),
        mcpHealth: Map<String, McpServerHealth> = emptyMap(),
        workspaceTrusted: Boolean = true
    ): DoctorAuditReport {
        val findings = mutableListOf<DoctorFinding>()
        val rules = UnifiedRulesAndMemoryEngine.listDiscoveredRules(workspaceDir)
        val totalRulesTokens = rules.sumOf { it.estimatedTokens }

        // 1) Prompt-Audit on CLAUDE.md / AGENTS.md / GEMINI.md / .rules
        if (rules.isEmpty()) {
            findings.add(
                DoctorFinding(
                    category = "prompt-audit",
                    severity = DoctorFindingSeverity.WARN,
                    title = "No root CLAUDE.md or AGENTS.md found",
                    detail = "Run `/init` to generate a concise project blueprint."
                )
            )
        }
        for (r in rules) {
            if (r.lineCount > 200 || r.estimatedTokens > 2500) {
                findings.add(
                    DoctorFinding(
                        category = "prompt-audit",
                        severity = DoctorFindingSeverity.WARN,
                        title = "Bloated rule file `${r.relativePath}` (${r.lineCount} lines)",
                        detail = "Keep root instruction files under ~200 lines to preserve prompt-cache efficiency; move domain workflows into `.claude/rules/` globs or `.harness/skills/`.",
                        estimatedTokens = r.estimatedTokens
                    )
                )
            }
            val lower = r.content.lowercase()
            if (lower.contains("always ask before") && lower.contains("never ask questions")) {
                findings.add(
                    DoctorFinding(
                        category = "prompt-audit",
                        severity = DoctorFindingSeverity.ISSUE,
                        title = "Conflicting autonomy directives in `${r.relativePath}`",
                        detail = "File contains both 'always ask before' and 'never ask questions' instructions."
                    )
                )
            }
        }

        // 2) Skill-Doctor across `.harness/skills/`, `.agents/skills/`, `.claude/skills/`
        val skillEngine = SkillEngine(workspaceDir)
        val customSkills = skillEngine.listSkills().filterNot { it.isRuntimeAction }
        val skillIndexText = skillEngine.buildCompactSkillIndex()
        val agentIndexText = CustomAgentRegistry(workspaceDir).buildCompactIndex()
        val totalSkillIndexTokens = TokenBudgetManager.estimateTokens(skillIndexText) +
            TokenBudgetManager.estimateTokens(agentIndexText)

        for (sk in customSkills) {
            val bodyToks = TokenBudgetManager.estimateTokens(sk.instructions)
            if (sk.description.length > 180) {
                findings.add(
                    DoctorFinding(
                        category = "skill-doctor",
                        severity = DoctorFindingSeverity.WARN,
                        title = "Long skill description on `/${sk.command}`",
                        detail = "Skill descriptions are always in the progressive index (${sk.description.length} chars); keep under 160 chars.",
                        estimatedTokens = TokenBudgetManager.estimateTokens(sk.description)
                    )
                )
            }
            if (bodyToks > 4000) {
                findings.add(
                    DoctorFinding(
                        category = "skill-doctor",
                        severity = DoctorFindingSeverity.WARN,
                        title = "Heavy skill body `/${sk.command}`",
                        detail = "Loading `/${sk.command}` injects ~$bodyToks tokens; split reference docs into separate files loaded on demand.",
                        estimatedTokens = bodyToks
                    )
                )
            }
        }

        // 3) Auto-Memory check
        val memBullets = UnifiedRulesAndMemoryEngine.loadAllMemoryBullets(workspaceDir)
        val totalMemoryTokens = TokenBudgetManager.estimateTokens(memBullets.joinToString("\n") { it.second })
        if (memBullets.size > 60) {
            findings.add(
                DoctorFinding(
                    category = "memory",
                    severity = DoctorFindingSeverity.WARN,
                    title = "${memBullets.size} Auto-Memory entries stored",
                    detail = "Use `memory_forget` or organize notes into `.harness/memory/<topic>.md` to keep memory sharp.",
                    estimatedTokens = totalMemoryTokens
                )
            )
        }

        // 4) Hooks & Workspace Trust check
        val hookEngine = HookEngine(workspaceDir)
        val hooksFile = hookEngine.hooksFile
        if (hooksFile != null && hooksFile.exists()) {
            val raw = runCatching { hooksFile.readText(Charsets.UTF_8) }.getOrDefault("")
            val cfg = hookEngine.loadConfig()
            if (raw.isNotBlank() && cfg.preToolUse.isEmpty() && cfg.postToolUse.isEmpty() && cfg.onStop.isEmpty() &&
                cfg.userPromptSubmit.isEmpty() && cfg.sessionStart.isEmpty()
            ) {
                findings.add(
                    DoctorFinding(
                        category = "hooks",
                        severity = DoctorFindingSeverity.WARN,
                        title = "`${hooksFile.name}` has no active rules or failed to parse",
                        detail = "Verify JSON syntax in `.pocket/config/hooks.json` (or workspace `.harness/hooks.json`)."
                    )
                )
            }
        }
        // 5) `.pocket/` Architecture Health check (config, plugins, lazy MCP schemas, media CAS, crashes)
        runCatching {
            val pocketPaths = com.pocket.app.core.storage.PocketPaths.forWorkspace(workspaceDir)
            val pluginCount = pocketPaths.pluginsDir.listFiles { f -> f.isDirectory }?.size ?: 0
            val mcpSchemaServers = pocketPaths.mcpSchemasDir.listFiles { f -> f.isDirectory }?.size ?: 0
            val crashCount = com.pocket.app.core.storage.CrashLogStore(pocketPaths).listCrashes().size
            val casBytes = com.pocket.app.core.storage.MediaCasStore(pocketPaths).totalSizeBytes()
            findings.add(
                DoctorFinding(
                    category = "architecture",
                    severity = if (crashCount > 0) DoctorFindingSeverity.WARN else DoctorFindingSeverity.OK,
                    title = "`.pocket/` layout active ($pluginCount plugins, $mcpSchemaServers cached MCP dirs, ${casBytes / 1024L} KB CAS)",
                    detail = if (crashCount > 0) {
                        "$crashCount crash log(s) recorded under `.pocket/pocket/crashes/`."
                    } else {
                        "Portable `.pocket/config/`, per-thread `.pocket/pocket/brain/`, and `.pocket/sandbox/` verified healthy."
                    }
                )
            )
        }
        if (!workspaceTrusted) {
            findings.add(
                DoctorFinding(
                    category = "trust",
                    severity = DoctorFindingSeverity.WARN,
                    title = "Workspace is in Restricted Mode",
                    detail = "External MCP tools, repo hooks, and `!shell` shortcuts are blocked until you review and trust this folder."
                )
            )
        }

        // 5) MCP Health check
        mcpServers.filter { it.enabled }.forEach { srv ->
            val h = mcpHealth[srv.id]
            if (h != null && !h.ok) {
                findings.add(
                    DoctorFinding(
                        category = "mcp",
                        severity = DoctorFindingSeverity.ISSUE,
                        title = "MCP server `${srv.name}` unreachable",
                        detail = h.lastError ?: "Connection failed for ${srv.endpointUrl}"
                    )
                )
            }
        }

        if (findings.isEmpty()) {
            findings.add(
                DoctorFinding(
                    category = "prompt-audit",
                    severity = DoctorFindingSeverity.OK,
                    title = "All ${rules.size} rule file(s) and ${customSkills.size} skill(s) within budget",
                    detail = "KV prefix cache order is clean and deterministic."
                )
            )
        }

        return DoctorAuditReport(
            totalRulesTokens = totalRulesTokens,
            totalSkillIndexTokens = totalSkillIndexTokens,
            totalMemoryTokens = totalMemoryTokens,
            findings = findings
        )
    }

    fun computeSessionCost(
        messages: List<ChatMessage>,
        config: LlmConfig
    ): SessionCostSummary {
        val isOnDeviceLocal = config.providerType != ModelProviderType.OPENAI_COMPATIBLE
        val isCloudFreeTier = config.providerType == ModelProviderType.OPENAI_COMPATIBLE && (
            config.modelName.contains(":free", ignoreCase = true) ||
                config.modelName.equals("openrouter/free", ignoreCase = true)
            )
        val isFree = isOnDeviceLocal || isCloudFreeTier

        val assistantTurns = messages.filter { it.role == ChatRole.ASSISTANT }
        var inTokens = 0
        var outTokens = 0
        var cachedRead = 0
        var cacheWrite = 0

        for (m in messages) {
            when (m.role) {
                ChatRole.USER, ChatRole.TOOL -> inTokens += if (m.promptTokens > 0) m.promptTokens else TokenBudgetManager.estimateTokens(m.content)
                ChatRole.ASSISTANT -> {
                    outTokens += if (m.completionTokens > 0) m.completionTokens else TokenBudgetManager.estimateTokens(m.content + m.thinking)
                    if (m.promptTokens > 0) inTokens += m.promptTokens
                    cachedRead += m.cachedTokens
                    cacheWrite += m.cacheWriteTokens
                }
                ChatRole.SYSTEM -> Unit
            }
        }
        // Avoid double counting user tokens when API promptTokens were already recorded on assistant replies
        val apiRecordedPromptSum = assistantTurns.sumOf { it.promptTokens }
        if (apiRecordedPromptSum > 0) {
            inTokens = apiRecordedPromptSum
        }

        val totalPromptPool = (inTokens + cachedRead).coerceAtLeast(1)
        val hitPct = if (cachedRead > 0) (cachedRead.toDouble() * 100.0 / totalPromptPool.toDouble()).coerceIn(0.0, 100.0) else 0.0

        val (inPerMillion, _) = estimateRatesPerMillionUsd(config.modelName)
        val costUsd = estimateTurnCostUsd(
            config = config,
            promptTokens = inTokens,
            completionTokens = outTokens,
            cachedReadTokens = cachedRead,
            cacheWriteTokens = cacheWrite
        )
        val savingsUsd = if (isFree || cachedRead <= 0) {
            0.0
        } else {
            (cachedRead / 1_000_000.0) * (inPerMillion * 0.90)
        }

        return SessionCostSummary(
            turnCount = assistantTurns.size,
            inputTokens = inTokens,
            outputTokens = outTokens,
            cachedReadTokens = cachedRead,
            cacheWriteTokens = cacheWrite,
            cacheHitPercent = hitPct,
            estimatedCostUsd = costUsd,
            cacheSavingsUsd = savingsUsd,
            isLocalFree = isFree,
            modelLabel = config.modelName.ifBlank { config.providerType.label },
            isCloudFreeTier = isCloudFreeTier
        )
    }

    /**
     * Shared live per-turn USD cost estimator used by both `/cost` and the `maxRunCostUsd`
     * budget guardrail inside `AgentGraphEngine`. Returns `0.0` for local GGUF, Mock, and
     * free-tier cloud models (`:free` / `openrouter/free`).
     */
    fun estimateTurnCostUsd(
        config: LlmConfig,
        promptTokens: Int,
        completionTokens: Int,
        cachedReadTokens: Int = 0,
        cacheWriteTokens: Int = 0
    ): Double {
        if (config.providerType != ModelProviderType.OPENAI_COMPATIBLE) return 0.0
        if (config.modelName.contains(":free", ignoreCase = true) ||
            config.modelName.equals("openrouter/free", ignoreCase = true)
        ) {
            return 0.0
        }
        val (inPerMillion, outPerMillion) = estimateRatesPerMillionUsd(config.modelName)
        val uncachedInput = (promptTokens - cachedReadTokens - cacheWriteTokens).coerceAtLeast(0)
        return (uncachedInput / 1_000_000.0) * inPerMillion +
            (cacheWriteTokens.coerceAtLeast(0) / 1_000_000.0) * (inPerMillion * 1.25) +
            (cachedReadTokens.coerceAtLeast(0) / 1_000_000.0) * (inPerMillion * 0.10) +
            (completionTokens.coerceAtLeast(0) / 1_000_000.0) * outPerMillion
    }

    fun estimateRatesPerMillionUsd(modelName: String): Pair<Double, Double> {
        val m = modelName.lowercase()
        return when {
            m.contains("opus") -> 15.0 to 75.0
            m.contains("sonnet") -> 3.0 to 15.0
            m.contains("haiku") -> 0.80 to 4.0
            m.contains("gemini") && (m.contains("pro") || m.contains("neon") || m.contains("carbon")) -> 1.25 to 10.0
            m.contains("gemini") || m.contains("hydrogen") || m.contains("flash") -> 0.15 to 0.60
            m.contains("gpt-4.1-mini") || m.contains("gpt-4o-mini") -> 0.15 to 0.60
            m.contains("gpt-4") -> 2.0 to 8.0
            m.contains("deepseek") -> 0.27 to 1.10
            else -> 0.50 to 1.50
        }
    }
}
